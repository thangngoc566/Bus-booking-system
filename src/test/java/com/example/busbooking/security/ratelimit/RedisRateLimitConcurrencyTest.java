package com.example.busbooking.security.ratelimit;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class RedisRateLimitConcurrencyTest {

    @Test
    void concurrentBurstAgainstSingleIpEnforcesExactQuotaAtomically() throws Exception {
        MutableClock clock = new MutableClock(1_700_000_000_000L);
        StringRedisTemplate redis = stubAtomicFixedWindowRedis(clock, null);
        SimpleMeterRegistry meters = new SimpleMeterRegistry();

        AuthRateLimitProperties props = defaultProps();
        props.setLoginLimit(10);
        props.setWindowSeconds(60);

        RedisAuthRequestRateLimiter limiter = new RedisAuthRequestRateLimiter(props, clock, redis, meters);

        int totalThreads = 40;
        CountDownLatch ready = new CountDownLatch(totalThreads);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(totalThreads);
        try {
            List<Future<AuthRequestRateLimiter.Decision>> futures = new ArrayList<>();
            for (int i = 0; i < totalThreads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    awaitLatch(start);
                    return limiter.consume("203.0.113.10", "/api/auth/login");
                }));
            }

            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            int allowed = 0;
            int blocked = 0;
            for (Future<AuthRequestRateLimiter.Decision> future : futures) {
                AuthRequestRateLimiter.Decision decision = future.get(5, TimeUnit.SECONDS);
                if (decision.allowed()) {
                    allowed++;
                    assertThat(decision.retryAfterSeconds()).isZero();
                } else {
                    blocked++;
                    assertThat(decision.retryAfterSeconds()).isBetween(1L, 60L);
                }
            }

            assertThat(allowed).isEqualTo(10);
            assertThat(blocked).isEqualTo(30);
            assertThat(meters.counter("busbooking.ratelimit.requests",
                    "endpoint", "/api/auth/login", "result", "allowed").count()).isEqualTo(10.0);
            assertThat(meters.counter("busbooking.ratelimit.requests",
                    "endpoint", "/api/auth/login", "result", "blocked").count()).isEqualTo(30.0);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentTrafficAcrossAllFiveEndpointsAndMultipleIpsIsIsolated() throws Exception {
        MutableClock clock = new MutableClock(1_700_000_000_000L);
        StringRedisTemplate redis = stubAtomicFixedWindowRedis(clock, null);
        SimpleMeterRegistry meters = new SimpleMeterRegistry();

        AuthRateLimitProperties props = defaultProps();
        props.setRegisterLimit(4);
        props.setLoginLimit(6);
        props.setVerifyLimit(8);
        props.setResendLimit(3);
        props.setBookingLimit(5);

        RedisAuthRequestRateLimiter limiter = new RedisAuthRequestRateLimiter(props, clock, redis, meters);

        Map<String, Integer> expectedQuotas = Map.of(
                "/api/auth/register", 4,
                "/api/auth/login", 6,
                "/api/auth/verify-email", 8,
                "/api/auth/resend-verification", 3,
                "/api/bookings", 5
        );
        List<String> ips = List.of("10.0.0.1", "10.0.0.2", "10.0.0.3");
        int attemptsPerBucket = 12;

        ConcurrentHashMap<String, AtomicInteger> allowedByBucket = new ConcurrentHashMap<>();
        ExecutorService pool = Executors.newFixedThreadPool(16);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (String ip : ips) {
                for (String path : expectedQuotas.keySet()) {
                    String bucket = ip + "|" + path;
                    allowedByBucket.put(bucket, new AtomicInteger());
                    for (int i = 0; i < attemptsPerBucket; i++) {
                        futures.add(pool.submit(() -> {
                            AuthRequestRateLimiter.Decision d = limiter.consume(ip, path);
                            if (d.allowed()) {
                                allowedByBucket.get(bucket).incrementAndGet();
                            }
                        }));
                    }
                }
            }
            for (Future<?> future : futures) {
                future.get(5, TimeUnit.SECONDS);
            }

            for (String ip : ips) {
                for (Map.Entry<String, Integer> entry : expectedQuotas.entrySet()) {
                    String bucket = ip + "|" + entry.getKey();
                    assertThat(allowedByBucket.get(bucket).get())
                            .as("Allowed count for %s", bucket)
                            .isEqualTo(entry.getValue());
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void windowExpiryResetsCounterCleanlyForNextWindow() {
        MutableClock clock = new MutableClock(1_700_000_000_000L);
        StringRedisTemplate redis = stubAtomicFixedWindowRedis(clock, null);
        AuthRateLimitProperties props = defaultProps();
        props.setBookingLimit(3);
        props.setWindowSeconds(30);

        RedisAuthRequestRateLimiter limiter = new RedisAuthRequestRateLimiter(props, clock, redis, new SimpleMeterRegistry());

        assertThat(limiter.consume("198.51.100.7", "/api/bookings").allowed()).isTrue();
        assertThat(limiter.consume("198.51.100.7", "/api/bookings").allowed()).isTrue();
        assertThat(limiter.consume("198.51.100.7", "/api/bookings").allowed()).isTrue();

        clock.advanceSeconds(10);
        AuthRequestRateLimiter.Decision blocked = limiter.consume("198.51.100.7", "/api/bookings");
        assertThat(blocked.allowed()).isFalse();
        assertThat(blocked.retryAfterSeconds()).isEqualTo(20L);

        // Advance past window expiry -> counter resets cleanly
        clock.advanceSeconds(20);
        assertThat(limiter.consume("198.51.100.7", "/api/bookings").allowed()).isTrue();
    }

    @Test
    @SuppressWarnings("unchecked")
    void nullRemoteAddressUsesUnknownKeyAndClampsNonPositiveTtlToOneSecond() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        AtomicReference<String> capturedKey = new AtomicReference<>();
        doAnswer(inv -> {
            List<String> keys = inv.getArgument(1);
            capturedKey.set(keys.get(0));
            return List.of(11L, 0L);
        }).when(redis).execute(any(RedisScript.class), anyList(), anyString());

        AuthRateLimitProperties props = defaultProps();
        props.setLoginLimit(10);

        RedisAuthRequestRateLimiter limiter = new RedisAuthRequestRateLimiter(
                props, Clock.systemUTC(), redis, new SimpleMeterRegistry());

        AuthRequestRateLimiter.Decision decision = limiter.consume(null, "/api/auth/login");

        assertThat(capturedKey.get()).isEqualTo("busbooking:rl:/api/auth/login:unknown");
        assertThat(decision.allowed()).isFalse();
        assertThat(decision.retryAfterSeconds()).isEqualTo(1L);
    }

    @Test
    @SuppressWarnings("unchecked")
    void emptyOrShortRedisResponseHonorsFailOpenAndFailClosedPolicies() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        SimpleMeterRegistry meters = new SimpleMeterRegistry();

        // Fail-open with null script response
        doReturn(null).when(redis).execute(any(RedisScript.class), anyList(), anyString());
        AuthRateLimitProperties openProps = defaultProps();
        openProps.setRedisFailOpen(true);
        RedisAuthRequestRateLimiter failOpenLimiter = new RedisAuthRequestRateLimiter(
                openProps, Clock.systemUTC(), redis, meters);

        AuthRequestRateLimiter.Decision openDecision = failOpenLimiter.consume("10.0.0.9", "/api/auth/login");
        assertThat(openDecision.allowed()).isTrue();
        assertThat(openDecision.retryAfterSeconds()).isZero();
        assertThat(meters.counter("busbooking.ratelimit.requests",
                "endpoint", "/api/auth/login", "result", "fallback_allow").count()).isEqualTo(1.0);

        // Fail-closed with malformed 1-element response
        doReturn(List.of(1L)).when(redis).execute(any(RedisScript.class), anyList(), anyString());
        AuthRateLimitProperties closedProps = defaultProps();
        closedProps.setRedisFailOpen(false);
        closedProps.setWindowSeconds(45);
        RedisAuthRequestRateLimiter failClosedLimiter = new RedisAuthRequestRateLimiter(
                closedProps, Clock.systemUTC(), redis, meters);

        AuthRequestRateLimiter.Decision closedDecision = failClosedLimiter.consume("10.0.0.9", "/api/auth/login");
        assertThat(closedDecision.allowed()).isFalse();
        assertThat(closedDecision.retryAfterSeconds()).isEqualTo(45L);
        assertThat(meters.counter("busbooking.ratelimit.requests",
                "endpoint", "/api/auth/login", "result", "fallback_deny").count()).isEqualTo(1.0);
    }

    @Test
    @SuppressWarnings("unchecked")
    void concurrentRedisOutageAppliesFailOpenAndFailClosedConsistently() throws Exception {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        doThrow(new RuntimeException("Redis connection reset"))
                .when(redis).execute(any(RedisScript.class), anyList(), anyString());

        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        AuthRateLimitProperties openProps = defaultProps();
        openProps.setRedisFailOpen(true);
        AuthRateLimitProperties closedProps = defaultProps();
        closedProps.setRedisFailOpen(false);
        closedProps.setWindowSeconds(60);

        RedisAuthRequestRateLimiter openLimiter = new RedisAuthRequestRateLimiter(openProps, Clock.systemUTC(), redis, meters);
        RedisAuthRequestRateLimiter closedLimiter = new RedisAuthRequestRateLimiter(closedProps, Clock.systemUTC(), redis, meters);

        int threads = 20;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<AuthRequestRateLimiter.Decision>> openFutures = new ArrayList<>();
            List<Future<AuthRequestRateLimiter.Decision>> closedFutures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                String ip = "192.0.2." + i;
                openFutures.add(pool.submit(() -> openLimiter.consume(ip, "/api/auth/register")));
                closedFutures.add(pool.submit(() -> closedLimiter.consume(ip, "/api/auth/resend-verification")));
            }
            for (Future<AuthRequestRateLimiter.Decision> f : openFutures) {
                assertThat(f.get(5, TimeUnit.SECONDS).allowed()).isTrue();
            }
            for (Future<AuthRequestRateLimiter.Decision> f : closedFutures) {
                AuthRequestRateLimiter.Decision d = f.get(5, TimeUnit.SECONDS);
                assertThat(d.allowed()).isFalse();
                assertThat(d.retryAfterSeconds()).isEqualTo(60L);
            }
            assertThat(meters.counter("busbooking.ratelimit.requests",
                    "endpoint", "/api/auth/register", "result", "fallback_allow").count()).isEqualTo(20.0);
            assertThat(meters.counter("busbooking.ratelimit.requests",
                    "endpoint", "/api/auth/resend-verification", "result", "fallback_deny").count()).isEqualTo(20.0);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void untrackedPathsAndZeroBookingLimitBypassRedisCompletely() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        AuthRateLimitProperties props = defaultProps();
        props.setBookingLimit(0);

        RedisAuthRequestRateLimiter limiter = new RedisAuthRequestRateLimiter(
                props, Clock.systemUTC(), redis, new SimpleMeterRegistry());

        assertThat(limiter.consume("127.0.0.1", "/api/bookings").allowed()).isTrue();
        assertThat(limiter.consume("127.0.0.1", "/api/trips").allowed()).isTrue();
        assertThat(limiter.consume("127.0.0.1", "/api/locations").allowed()).isTrue();
        verifyNoInteractions(redis);
    }

    @Test
    void propertiesValidationRejectsInvalidBoundsAndAcceptsValidEdges() {
        AuthRateLimitProperties validEdge = defaultProps();
        validEdge.setWindowSeconds(86400);
        validEdge.setMaxKeys(100_000);
        validEdge.setRegisterLimit(1);
        validEdge.setLoginLimit(1_000_000);
        validEdge.setBookingLimit(0);
        validEdge.validate();

        AuthRateLimitProperties zeroWindow = defaultProps();
        zeroWindow.setWindowSeconds(0);
        assertThatThrownBy(zeroWindow::validate).isInstanceOf(IllegalStateException.class);

        AuthRateLimitProperties hugeWindow = defaultProps();
        hugeWindow.setWindowSeconds(86401);
        assertThatThrownBy(hugeWindow::validate).isInstanceOf(IllegalStateException.class);

        AuthRateLimitProperties negativeBooking = defaultProps();
        negativeBooking.setBookingLimit(-1);
        assertThatThrownBy(negativeBooking::validate).isInstanceOf(IllegalStateException.class);

        AuthRateLimitProperties zeroMaxKeys = defaultProps();
        zeroMaxKeys.setMaxKeys(0);
        assertThatThrownBy(zeroMaxKeys::validate).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void inMemoryFallbackEnforcesMaxKeysCapAndReclaimsExpiredWindows() {
        MutableClock clock = new MutableClock(1_700_000_000_000L);
        AuthRateLimitProperties props = defaultProps();
        props.setMaxKeys(2);
        props.setLoginLimit(5);
        props.setWindowSeconds(60);

        AuthRequestRateLimiter limiter = new AuthRequestRateLimiter(props, clock);

        assertThat(limiter.consume("10.1.1.1", "/api/auth/login").allowed()).isTrue();
        assertThat(limiter.consume("10.1.1.2", "/api/auth/login").allowed()).isTrue();

        // 3rd distinct key hits maxKeys=2 cap
        clock.advanceSeconds(5);
        AuthRequestRateLimiter.Decision capped = limiter.consume("10.1.1.3", "/api/auth/login");
        assertThat(capped.allowed()).isFalse();
        assertThat(capped.retryAfterSeconds()).isEqualTo(55L);

        // Once window expires, cleanup reclaims expired keys and admits new IP
        clock.advanceSeconds(55);
        assertThat(limiter.consume("10.1.1.3", "/api/auth/login").allowed()).isTrue();
    }

    private static AuthRateLimitProperties defaultProps() {
        return new AuthRateLimitProperties();
    }

    @SuppressWarnings("unchecked")
    private static StringRedisTemplate stubAtomicFixedWindowRedis(
            MutableClock clock, AtomicReference<String> lastKey) {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ConcurrentHashMap<String, Bucket> buckets = new ConcurrentHashMap<>();

        doAnswer(inv -> {
            List<String> keys = inv.getArgument(1);
            String key = keys.get(0);
            if (lastKey != null) {
                lastKey.set(key);
            }
            long windowSeconds = Long.parseLong(inv.getArgument(2));
            long nowSec = clock.instant().getEpochSecond();

            long[] out = new long[2];
            buckets.compute(key, (k, existing) -> {
                if (existing == null || nowSec >= existing.expiresAtSec) {
                    long expiresAt = nowSec + windowSeconds;
                    out[0] = 1L;
                    out[1] = windowSeconds;
                    return new Bucket(1L, expiresAt);
                }
                long nextCount = existing.count + 1L;
                long remaining = Math.max(1L, existing.expiresAtSec - nowSec);
                out[0] = nextCount;
                out[1] = remaining;
                return new Bucket(nextCount, existing.expiresAtSec);
            });
            return List.of(out[0], out[1]);
        }).when(redis).execute(any(RedisScript.class), anyList(), anyString());

        return redis;
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new AssertionError("Timed out waiting for start gate");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while awaiting latch", ex);
        }
    }

    private record Bucket(long count, long expiresAtSec) {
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

        void advanceSeconds(long seconds) {
            millis.addAndGet(seconds * 1_000L);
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