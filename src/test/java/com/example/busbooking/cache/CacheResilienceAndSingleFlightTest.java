package com.example.busbooking.cache;

import com.example.busbooking.observability.CacheMetricsRecorder;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CacheResilienceAndSingleFlightTest {

    public record SampleItem(Long id, String name) {
    }

    private static final TypeReference<List<SampleItem>> ITEM_LIST_TYPE = new TypeReference<>() { };

    @Test
    void disabledCircuitAlwaysAllowsRequestsAndStaysClosed() {
        RedisFailureCircuit circuit = RedisFailureCircuit.disabled();

        assertThat(circuit.isEnabled()).isFalse();
        for (int i = 0; i < 20; i++) {
            circuit.recordFailure();
            assertThat(circuit.allowRequest()).isTrue();
            assertThat(circuit.currentState()).isEqualTo(RedisFailureCircuit.State.CLOSED);
        }
    }

    @Test
    void circuitOpensAtThresholdBlocksDuringCooldownAndClosesAfterHalfOpenProbeSucceeds() {
        MutableClock clock = new MutableClock(1_000_000L);
        RedisFailureCircuit circuit = new RedisFailureCircuit(3, Duration.ofSeconds(10), clock);

        assertThat(circuit.allowRequest()).isTrue();
        circuit.recordFailure();
        circuit.recordFailure();
        assertThat(circuit.currentState()).isEqualTo(RedisFailureCircuit.State.CLOSED);
        assertThat(circuit.consecutiveFailures()).isEqualTo(2);

        // Success resets streak before reaching threshold
        circuit.recordSuccess();
        assertThat(circuit.consecutiveFailures()).isZero();

        // Three consecutive failures trip the circuit to OPEN
        circuit.recordFailure();
        circuit.recordFailure();
        circuit.recordFailure();
        assertThat(circuit.currentState()).isEqualTo(RedisFailureCircuit.State.OPEN);
        assertThat(circuit.allowRequest()).isFalse();

        // Still blocked right before cooldown expires
        clock.advanceMillis(9_999L);
        assertThat(circuit.allowRequest()).isFalse();

        // Cooldown elapsed -> transitions to HALF_OPEN allowing exactly one probe
        clock.advanceMillis(1L);
        assertThat(circuit.allowRequest()).isTrue();
        assertThat(circuit.currentState()).isEqualTo(RedisFailureCircuit.State.HALF_OPEN);
        assertThat(circuit.allowRequest()).isFalse();

        // Probe succeeds -> circuit closes and resumes traffic
        circuit.recordSuccess();
        assertThat(circuit.currentState()).isEqualTo(RedisFailureCircuit.State.CLOSED);
        assertThat(circuit.consecutiveFailures()).isZero();
        assertThat(circuit.allowRequest()).isTrue();
    }

    @Test
    void halfOpenProbeFailureReopensCircuitAndRestartsCooldown() {
        MutableClock clock = new MutableClock(5_000_000L);
        RedisFailureCircuit circuit = new RedisFailureCircuit(2, Duration.ofSeconds(5), clock);

        circuit.recordFailure();
        circuit.recordFailure();
        assertThat(circuit.currentState()).isEqualTo(RedisFailureCircuit.State.OPEN);

        clock.advanceMillis(5_000L);
        assertThat(circuit.allowRequest()).isTrue();
        assertThat(circuit.currentState()).isEqualTo(RedisFailureCircuit.State.HALF_OPEN);

        // Probe fails -> immediately OPEN with fresh 5s cooldown
        circuit.recordFailure();
        assertThat(circuit.currentState()).isEqualTo(RedisFailureCircuit.State.OPEN);
        assertThat(circuit.allowRequest()).isFalse();

        clock.advanceMillis(4_999L);
        assertThat(circuit.allowRequest()).isFalse();

        clock.advanceMillis(1L);
        assertThat(circuit.allowRequest()).isTrue();

        circuit.reset();
        assertThat(circuit.currentState()).isEqualTo(RedisFailureCircuit.State.CLOSED);
        assertThat(circuit.consecutiveFailures()).isZero();
    }

    @Test
    void singleFlightCoalescesConcurrentCallersForSameKeyIntoSingleLoaderExecution() throws Exception {
        SingleFlightCoalescer coalescer = new SingleFlightCoalescer();
        AtomicInteger loaderCalls = new AtomicInteger();
        CountDownLatch leaderEntered = new CountDownLatch(1);
        CountDownLatch allowLeaderFinish = new CountDownLatch(1);
        int waiterCount = 15;

        ExecutorService pool = Executors.newFixedThreadPool(waiterCount + 1);
        try {
            Future<String> leader = pool.submit(() -> coalescer.execute("hot-key", () -> {
                loaderCalls.incrementAndGet();
                leaderEntered.countDown();
                awaitQuietly(allowLeaderFinish);
                return "payload-v1";
            }));

            assertThat(leaderEntered.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(coalescer.inFlightCount()).isEqualTo(1);

            List<Future<String>> waiters = new ArrayList<>();
            for (int i = 0; i < waiterCount; i++) {
                waiters.add(pool.submit(() -> coalescer.execute("hot-key", () -> {
                    loaderCalls.incrementAndGet();
                    return "unexpected-duplicate-load";
                })));
            }

            waitUntil(() -> coalescer.coalescedWaiters() == waiterCount, 5_000L);
            allowLeaderFinish.countDown();

            assertThat(leader.get(5, TimeUnit.SECONDS)).isEqualTo("payload-v1");
            for (Future<String> waiter : waiters) {
                assertThat(waiter.get(5, TimeUnit.SECONDS)).isEqualTo("payload-v1");
            }

            assertThat(loaderCalls.get()).isEqualTo(1);
            assertThat(coalescer.leaderExecutions()).isEqualTo(1);
            assertThat(coalescer.coalescedWaiters()).isEqualTo(waiterCount);
            assertThat(coalescer.inFlightCount()).isZero();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void singleFlightPropagatesLoaderFailureAndCleansUpForRetry() throws Exception {
        SingleFlightCoalescer coalescer = new SingleFlightCoalescer();
        CountDownLatch leaderEntered = new CountDownLatch(1);
        CountDownLatch allowFail = new CountDownLatch(1);

        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            Future<String> leader = pool.submit(() -> coalescer.execute("failing-key", () -> {
                leaderEntered.countDown();
                awaitQuietly(allowFail);
                throw new IllegalStateException("db timeout");
            }));

            assertThat(leaderEntered.await(5, TimeUnit.SECONDS)).isTrue();
            Future<String> waiter = pool.submit(() -> coalescer.execute("failing-key", () -> "should-not-run"));
            waitUntil(() -> coalescer.coalescedWaiters() == 1, 5_000L);

            allowFail.countDown();

            assertThatThrownBy(() -> leader.get(5, TimeUnit.SECONDS))
                    .hasCauseInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("db timeout");
            assertThatThrownBy(() -> waiter.get(5, TimeUnit.SECONDS))
                    .hasCauseInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("db timeout");

            assertThat(coalescer.inFlightCount()).isZero();

            // Subsequent call succeeds cleanly
            String recovered = coalescer.execute("failing-key", () -> "recovered");
            assertThat(recovered).isEqualTo("recovered");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void singleFlightBypassesCoalescingForNullOrBlankKey() {
        SingleFlightCoalescer coalescer = new SingleFlightCoalescer();

        assertThat(coalescer.execute(null, () -> "null-ok")).isEqualTo("null-ok");
        assertThat(coalescer.execute("   ", () -> "blank-ok")).isEqualTo("blank-ok");
        assertThat(coalescer.leaderExecutions()).isZero();
        assertThat(coalescer.coalescedWaiters()).isZero();
    }

    @Test
    void corruptedJsonPayloadTriggersFallbackAndSelfEvictsKey() {
        Map<String, String> store = new ConcurrentHashMap<>();
        StringRedisTemplate redis = stubRedis(store, null);
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        RedisCacheSupport support = new RedisCacheSupport(
                redis, JsonMapper.builder().build(), new CacheMetricsRecorder(meters), 0);

        String itemKey = "busbooking:loc:v0:id:10";
        String listKey = "busbooking:loc:v0:q:_all_";
        store.put(itemKey, "{not-valid-json");
        store.put(listKey, "[broken-array");

        Optional<SampleItem> item = support.get("locations", itemKey, SampleItem.class);
        Optional<List<SampleItem>> list = support.get("locations", listKey, ITEM_LIST_TYPE);

        assertThat(item).isEmpty();
        assertThat(list).isEmpty();
        assertThat(store).doesNotContainKey(itemKey).doesNotContainKey(listKey);
        assertThat(meters.counter(CacheMetricsRecorder.CACHE_FALLBACKS_METRIC, "cache", "locations").count())
                .isEqualTo(2.0);
    }

    @Test
    void getOrLoadCoalescesConcurrentCacheMissesAndServesSubsequentHitsFromCache() throws Exception {
        Map<String, String> store = new ConcurrentHashMap<>();
        StringRedisTemplate redis = stubRedis(store, null);
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        CacheMetricsRecorder recorder = new CacheMetricsRecorder(meters);
        SingleFlightCoalescer coalescer = new SingleFlightCoalescer();
        RedisCacheSupport support = new RedisCacheSupport(
                redis, JsonMapper.builder().build(), recorder, 0,
                RedisFailureCircuit.disabled(), coalescer);

        String key = "busbooking:op:v0:q:_all_:st:*";
        AtomicInteger dbCalls = new AtomicInteger();
        CountDownLatch leaderEntered = new CountDownLatch(1);
        CountDownLatch allowDbReturn = new CountDownLatch(1);
        int waitersCount = 12;

        ExecutorService pool = Executors.newFixedThreadPool(waitersCount + 1);
        try {
            Future<List<SampleItem>> leader = pool.submit(() ->
                    support.getOrLoad("operators", key, ITEM_LIST_TYPE, 300, () -> {
                        dbCalls.incrementAndGet();
                        leaderEntered.countDown();
                        awaitQuietly(allowDbReturn);
                        return List.of(new SampleItem(1L, "Phuong Trang"));
                    }));

            assertThat(leaderEntered.await(5, TimeUnit.SECONDS)).isTrue();

            List<Future<List<SampleItem>>> waiters = new ArrayList<>();
            for (int i = 0; i < waitersCount; i++) {
                waiters.add(pool.submit(() ->
                        support.getOrLoad("operators", key, ITEM_LIST_TYPE, 300, () -> {
                            dbCalls.incrementAndGet();
                            return List.of(new SampleItem(99L, "Duplicate"));
                        })));
            }

            waitUntil(() -> coalescer.coalescedWaiters() == waitersCount, 5_000L);
            allowDbReturn.countDown();

            assertThat(leader.get(5, TimeUnit.SECONDS)).containsExactly(new SampleItem(1L, "Phuong Trang"));
            for (Future<List<SampleItem>> waiter : waiters) {
                assertThat(waiter.get(5, TimeUnit.SECONDS)).containsExactly(new SampleItem(1L, "Phuong Trang"));
            }
            assertThat(dbCalls.get()).isEqualTo(1);

            // Next lookup must be served purely from Redis cache
            List<SampleItem> cached = support.getOrLoad("operators", key, ITEM_LIST_TYPE, 300, () -> {
                dbCalls.incrementAndGet();
                return List.of();
            });
            assertThat(cached).containsExactly(new SampleItem(1L, "Phuong Trang"));
            assertThat(dbCalls.get()).isEqualTo(1);
            assertThat(meters.counter(CacheMetricsRecorder.CACHE_REQUESTS_METRIC,
                    "cache", "operators", "result", "hit").count()).isEqualTo(1.0);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void circuitBreakerShortCircuitsRedisCallsDuringOutageAndRecoversAfterCooldown() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(valueOps);
        when(valueOps.get(anyString())).thenThrow(new RuntimeException("Connection refused"));

        MutableClock clock = new MutableClock(10_000L);
        RedisFailureCircuit circuit = new RedisFailureCircuit(2, Duration.ofSeconds(15), clock);
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        RedisCacheSupport support = new RedisCacheSupport(
                redis, JsonMapper.builder().build(), new CacheMetricsRecorder(meters),
                0, circuit, new SingleFlightCoalescer());

        // 2 failures trip the circuit
        assertThat(support.getVersion(CacheKeys.OPERATORS_VERSION)).isNull();
        assertThat(support.getVersion(CacheKeys.OPERATORS_VERSION)).isNull();
        assertThat(circuit.currentState()).isEqualTo(RedisFailureCircuit.State.OPEN);

        // Subsequent calls short-circuit without invoking Redis
        assertThat(support.getVersion(CacheKeys.OPERATORS_VERSION)).isNull();
        assertThat(support.get("operators", "busbooking:op:v0:q:_all_:st:*", SampleItem.class)).isEmpty();
        support.put("operators", "busbooking:op:v0:q:_all_:st:*", new SampleItem(1L, "A"), 60);
        support.bumpVersion(CacheKeys.OPERATORS_VERSION);
        support.delete("busbooking:auth:user:1");

        verify(valueOps, times(2)).get(anyString());
        verify(valueOps, never()).set(anyString(), anyString(), any(Duration.class));
        verify(valueOps, never()).increment(anyString());
        verify(redis, never()).delete(anyString());

        // Redis comes back online after cooldown
        clock.advanceMillis(15_000L);
        doReturn("7").when(valueOps).get(CacheKeys.OPERATORS_VERSION);
        assertThat(support.getVersion(CacheKeys.OPERATORS_VERSION)).isEqualTo("7");
        assertThat(circuit.currentState()).isEqualTo(RedisFailureCircuit.State.CLOSED);
    }

    @Test
    void putAppliesTtlJitterWithinBoundsAndIgnoresNullOrNonPositiveTtl() {
        Map<String, String> store = new ConcurrentHashMap<>();
        AtomicReference<Duration> lastTtl = new AtomicReference<>();
        StringRedisTemplate redis = stubRedis(store, lastTtl);
        RedisCacheSupport support = new RedisCacheSupport(
                redis, JsonMapper.builder().build(), (CacheMetricsRecorder) null, 5);

        support.put("locations", "k-null", null, 60);
        support.put("locations", "k-zero", new SampleItem(1L, "X"), 0);
        support.put("locations", "k-neg", new SampleItem(1L, "X"), -10);
        assertThat(store).isEmpty();

        for (int i = 0; i < 30; i++) {
            support.put("locations", "k-" + i, new SampleItem((long) i, "Loc-" + i), 60);
            assertThat(lastTtl.get()).isNotNull();
            assertThat(lastTtl.get().getSeconds()).isBetween(60L, 65L);
        }
    }

    @Test
    void bumpVersionAndDeleteRecordEvictionMetricsAcrossAllCatalogs() {
        Map<String, String> store = new ConcurrentHashMap<>();
        StringRedisTemplate redis = stubRedis(store, null);
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        RedisCacheSupport support = new RedisCacheSupport(
                redis, JsonMapper.builder().build(), new CacheMetricsRecorder(meters), 0);

        support.bumpVersion(CacheKeys.LOCATIONS_VERSION);
        support.bumpVersion(CacheKeys.OPERATORS_VERSION);
        support.bumpVersion(CacheKeys.ROUTES_VERSION);
        support.bumpVersion(CacheKeys.VEHICLES_VERSION);
        support.bumpVersion(CacheKeys.TRIP_CATALOG_VERSION);
        support.bumpVersion(CacheKeys.TRIP_SEARCH_VERSION);
        support.delete(CacheKeys.authUser(42L));

        assertThat(meters.counter(CacheMetricsRecorder.CACHE_EVICTIONS_METRIC, "cache", "locations").count()).isEqualTo(1.0);
        assertThat(meters.counter(CacheMetricsRecorder.CACHE_EVICTIONS_METRIC, "cache", "operators").count()).isEqualTo(1.0);
        assertThat(meters.counter(CacheMetricsRecorder.CACHE_EVICTIONS_METRIC, "cache", "routes").count()).isEqualTo(1.0);
        assertThat(meters.counter(CacheMetricsRecorder.CACHE_EVICTIONS_METRIC, "cache", "vehicles").count()).isEqualTo(1.0);
        assertThat(meters.counter(CacheMetricsRecorder.CACHE_EVICTIONS_METRIC, "cache", "trip_detail").count()).isEqualTo(1.0);
        assertThat(meters.counter(CacheMetricsRecorder.CACHE_EVICTIONS_METRIC, "cache", "trip_search").count()).isEqualTo(2.0);
        assertThat(meters.counter(CacheMetricsRecorder.CACHE_EVICTIONS_METRIC, "cache", "auth_user").count()).isEqualTo(1.0);
    }

    @Test
    void cacheKeysEncodeUnicodeQueriesAndPaginationDeterministically() {
        String allLoc = CacheKeys.locationSearch("1", null);
        String emptyLoc = CacheKeys.locationSearch("1", "");
        String vnLoc = CacheKeys.locationSearch("1", "Hà Nội - Bến xe Mỹ Đình");
        String tripPage0 = CacheKeys.tripSearch("2", "3", 1L, 2L, LocalDate.of(2026, 12, 20), 0, 20);
        String tripPage1 = CacheKeys.tripSearch("2", "3", 1L, 2L, LocalDate.of(2026, 12, 20), 1, 20);
        String tripWildcard = CacheKeys.tripSearch("2", "3", null, null, null, 0, 20);

        assertThat(allLoc).isEqualTo(emptyLoc).endsWith(":q:_all_");
        assertThat(vnLoc).doesNotContain(" ").doesNotContain("ộ").startsWith("busbooking:loc:v1:q:");
        assertThat(tripPage0).isNotEqualTo(tripPage1);
        assertThat(tripWildcard).contains(":*:*:*:p0:sz20");
        assertThat(CacheKeys.routeById("4", 9L)).isEqualTo("busbooking:route:v4:id:9");
        assertThat(CacheKeys.vehicleById("5", 11L)).isEqualTo("busbooking:veh:v5:id:11");
    }

    @SuppressWarnings("unchecked")
    private static StringRedisTemplate stubRedis(Map<String, String> store, AtomicReference<Duration> lastTtl) {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(valueOps);
        when(valueOps.get(anyString())).thenAnswer(inv -> store.get(inv.getArgument(0)));
        doAnswer(inv -> {
            store.put(inv.getArgument(0), inv.getArgument(1));
            if (lastTtl != null) {
                lastTtl.set(inv.getArgument(2));
            }
            return null;
        }).when(valueOps).set(anyString(), anyString(), any(Duration.class));
        when(valueOps.increment(anyString())).thenAnswer(inv -> {
            String key = inv.getArgument(0);
            long next = Long.parseLong(store.getOrDefault(key, "0")) + 1L;
            store.put(key, Long.toString(next));
            return next;
        });
        when(redis.delete(anyString())).thenAnswer(inv -> store.remove(inv.getArgument(0)) != null);
        return redis;
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new AssertionError("Timed out waiting on latch");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while awaiting latch", ex);
        }
    }

    private static void waitUntil(java.util.function.BooleanSupplier condition, long timeoutMillis)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("Timed out waiting for expected concurrent state");
            }
            Thread.sleep(5);
        }
    }

    private static final class MutableClock extends Clock {
        private final AtomicLong millis;
        private final ZoneId zone;

        private MutableClock(long initialMillis) {
            this(initialMillis, ZoneOffset.UTC);
        }

        private MutableClock(long initialMillis, ZoneId zone) {
            this.millis = new AtomicLong(initialMillis);
            this.zone = zone;
        }

        void advanceMillis(long delta) {
            millis.addAndGet(delta);
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return new MutableClock(millis.get(), zone);
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(millis.get());
        }
    }
}