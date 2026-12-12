package com.example.busbooking.observability;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * Records cache hit, miss, eviction, fallback, and live hit-ratio metrics in Micrometer
 * independently of the underlying cache implementation.
 */
@Component
public class CacheMetricsRecorder {
    public static final String CACHE_REQUESTS_METRIC = "busbooking.cache.requests";
    public static final String CACHE_EVICTIONS_METRIC = "busbooking.cache.evictions";
    public static final String CACHE_FALLBACKS_METRIC = "busbooking.cache.fallbacks";
    public static final String CACHE_HIT_RATIO_METRIC = "busbooking.cache.hit.ratio";

    private final MeterRegistry meterRegistry;
    private final ConcurrentHashMap<String, CacheCounters> countersByCache = new ConcurrentHashMap<>();

    public CacheMetricsRecorder(MeterRegistry meterRegistry) {
        this.meterRegistry = Objects.requireNonNull(meterRegistry, "meterRegistry must not be null");
    }

    /**
     * Records a cache hit for the given logical cache name.
     */
    public void recordHit(String cacheName) {
        CacheCounters counters = counters(cacheName);
        counters.hits.increment();
        counters.hitCounter.increment();
    }

    /**
     * Records a cache miss for the given logical cache name.
     */
    public void recordMiss(String cacheName) {
        CacheCounters counters = counters(cacheName);
        counters.misses.increment();
        counters.missCounter.increment();
    }

    /**
     * Records a cache eviction for the given logical cache name.
     */
    public void recordEviction(String cacheName) {
        counters(cacheName).evictionCounter.increment();
    }

    /**
     * Records a cache fallback (e.g. falling back to PostgreSQL when cache is unavailable).
     */
    public void recordFallback(String cacheName) {
        counters(cacheName).fallbackCounter.increment();
    }

    /**
     * Returns the current hit ratio in {@code [0.0, 1.0]} for the given logical cache name.
     */
    public double hitRatio(String cacheName) {
        CacheCounters existing = countersByCache.get(normalizeCacheName(cacheName));
        return existing == null ? 0.0 : existing.hitRatio();
    }

    private CacheCounters counters(String cacheName) {
        return countersByCache.computeIfAbsent(normalizeCacheName(cacheName), this::createCounters);
    }

    private CacheCounters createCounters(String name) {
        LongAdder hits = new LongAdder();
        LongAdder misses = new LongAdder();
        Counter hitCounter = Counter.builder(CACHE_REQUESTS_METRIC)
                .description("Cache lookup outcomes by cache name and result")
                .tag("cache", name)
                .tag("result", "hit")
                .register(meterRegistry);
        Counter missCounter = Counter.builder(CACHE_REQUESTS_METRIC)
                .description("Cache lookup outcomes by cache name and result")
                .tag("cache", name)
                .tag("result", "miss")
                .register(meterRegistry);
        Counter evictionCounter = Counter.builder(CACHE_EVICTIONS_METRIC)
                .description("Cache evictions triggered by write operations")
                .tag("cache", name)
                .register(meterRegistry);
        Counter fallbackCounter = Counter.builder(CACHE_FALLBACKS_METRIC)
                .description("Cache fallback executions when the cache backend is unavailable")
                .tag("cache", name)
                .register(meterRegistry);

        CacheCounters counters = new CacheCounters(
                hits,
                misses,
                hitCounter,
                missCounter,
                evictionCounter,
                fallbackCounter);

        Gauge.builder(CACHE_HIT_RATIO_METRIC, counters, CacheCounters::hitRatio)
                .description("Cache hit ratio (0.0 to 1.0)")
                .tag("cache", name)
                .register(meterRegistry);

        return counters;
    }

    private static String normalizeCacheName(String cacheName) {
        if (cacheName == null) {
            return "unknown";
        }
        String trimmed = cacheName.strip();
        return trimmed.isEmpty() ? "unknown" : trimmed;
    }

    private static final class CacheCounters {
        private final LongAdder hits;
        private final LongAdder misses;
        private final Counter hitCounter;
        private final Counter missCounter;
        private final Counter evictionCounter;
        private final Counter fallbackCounter;

        private CacheCounters(
                LongAdder hits,
                LongAdder misses,
                Counter hitCounter,
                Counter missCounter,
                Counter evictionCounter,
                Counter fallbackCounter) {
            this.hits = hits;
            this.misses = misses;
            this.hitCounter = hitCounter;
            this.missCounter = missCounter;
            this.evictionCounter = evictionCounter;
            this.fallbackCounter = fallbackCounter;
        }

        private double hitRatio() {
            long totalHits = hits.sum();
            long total = totalHits + misses.sum();
            return total == 0L ? 0.0 : (double) totalHits / total;
        }
    }
}
