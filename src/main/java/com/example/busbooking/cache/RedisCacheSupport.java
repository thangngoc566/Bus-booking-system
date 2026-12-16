package com.example.busbooking.cache;

import com.example.busbooking.observability.CacheMetricsRecorder;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;

public final class RedisCacheSupport {
    private static final Logger log = LoggerFactory.getLogger(RedisCacheSupport.class);

    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;
    private final CacheMetricsRecorder metrics;
    private final long maxJitterSeconds;

    public RedisCacheSupport(StringRedisTemplate redis, ObjectMapper objectMapper,
                             CacheMetricsRecorder metrics, long maxJitterSeconds) {
        this.redis = redis;
        this.objectMapper = objectMapper;
        this.metrics = metrics;
        this.maxJitterSeconds = Math.max(0, maxJitterSeconds);
    }

    public RedisCacheSupport(StringRedisTemplate redis, ObjectMapper objectMapper,
                             MeterRegistry meters, long maxJitterSeconds) {
        this(redis, objectMapper, meters != null ? new CacheMetricsRecorder(meters) : null, maxJitterSeconds);
    }

    public <T> Optional<T> get(String cacheName, String key, Class<T> type) {
        try {
            String raw = redis.opsForValue().get(key);
            if (raw == null) {
                recordMiss(cacheName);
                return Optional.empty();
            }
            T value = objectMapper.readValue(raw, type);
            if (value == null) {
                recordMiss(cacheName);
                return Optional.empty();
            }
            recordHit(cacheName);
            return Optional.of(value);
        } catch (RuntimeException ex) {
            recordFallback(cacheName);
            log.warn("Redis read failed for cache={} key={}; falling back to database: {}",
                    cacheName, key, ex.getMessage());
            return Optional.empty();
        }
    }

    public <T> Optional<T> get(String cacheName, String key, TypeReference<T> typeRef) {
        try {
            String raw = redis.opsForValue().get(key);
            if (raw == null) {
                recordMiss(cacheName);
                return Optional.empty();
            }
            T value = objectMapper.readValue(raw, typeRef);
            if (value == null) {
                recordMiss(cacheName);
                return Optional.empty();
            }
            recordHit(cacheName);
            return Optional.of(value);
        } catch (RuntimeException ex) {
            recordFallback(cacheName);
            log.warn("Redis read failed for cache={} key={}; falling back to database: {}",
                    cacheName, key, ex.getMessage());
            return Optional.empty();
        }
    }

    public void put(String cacheName, String key, Object value, long baseTtlSeconds) {
        if (value == null || baseTtlSeconds <= 0) {
            return;
        }
        try {
            String json = objectMapper.writeValueAsString(value);
            long jitter = maxJitterSeconds > 0
                    ? ThreadLocalRandom.current().nextLong(maxJitterSeconds + 1)
                    : 0;
            redis.opsForValue().set(key, json, Duration.ofSeconds(baseTtlSeconds + jitter));
        } catch (RuntimeException ex) {
            recordFallback(cacheName);
            log.warn("Redis write failed for cache={} key={}: {}", cacheName, key, ex.getMessage());
        }
    }

    public void delete(String key) {
        try {
            redis.delete(key);
            recordEvictionForKey(key);
        } catch (RuntimeException ex) {
            recordFallbackForKey(key);
            log.warn("Redis delete failed for key={}: {}", key, ex.getMessage());
        }
    }

    public String getVersion(String versionKey) {
        try {
            String version = redis.opsForValue().get(versionKey);
            return (version == null || version.isBlank()) ? "0" : version;
        } catch (RuntimeException ex) {
            recordFallbackForKey(versionKey);
            log.warn("Redis version lookup failed for key={}: {}", versionKey, ex.getMessage());
            return null;
        }
    }

    public void bumpVersion(String versionKey) {
        try {
            redis.opsForValue().increment(versionKey);
            recordEvictionForKey(versionKey);
        } catch (RuntimeException ex) {
            recordFallbackForKey(versionKey);
            log.warn("Redis version bump failed for key={}: {}", versionKey, ex.getMessage());
        }
    }

    private void recordHit(String cacheName) {
        if (metrics != null) {
            metrics.recordHit(cacheName);
        }
    }

    private void recordMiss(String cacheName) {
        if (metrics != null) {
            metrics.recordMiss(cacheName);
        }
    }

    private void recordFallback(String cacheName) {
        if (metrics != null) {
            metrics.recordFallback(cacheName);
        }
    }

    private void recordEvictionForKey(String key) {
        if (metrics == null || key == null) {
            return;
        }
        if (key.contains(":v:trip-catalog")) {
            metrics.recordEviction("trip_detail");
            metrics.recordEviction("trip_search");
            return;
        }
        String cacheName = inferCacheName(key);
        if (cacheName != null) {
            metrics.recordEviction(cacheName);
        }
    }

    private void recordFallbackForKey(String key) {
        if (metrics == null || key == null) {
            return;
        }
        if (key.contains(":v:trip-catalog")) {
            metrics.recordFallback("trip_detail");
            return;
        }
        String cacheName = inferCacheName(key);
        if (cacheName != null) {
            metrics.recordFallback(cacheName);
        }
    }

    private static String inferCacheName(String key) {
        if (key.contains(":loc:") || key.contains(":v:locations")) {
            return "locations";
        }
        if (key.contains(":trip:detail:")) {
            return "trip_detail";
        }
        if (key.contains(":trip:search:") || key.contains(":v:trip-search")) {
            return "trip_search";
        }
        if (key.contains(":auth:user:")) {
            return "auth_user";
        }
        return null;
    }
}