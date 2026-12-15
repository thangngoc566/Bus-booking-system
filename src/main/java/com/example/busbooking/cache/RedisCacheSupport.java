package com.example.busbooking.cache;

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
    private final MeterRegistry meters;
    private final long maxJitterSeconds;

    public RedisCacheSupport(StringRedisTemplate redis, ObjectMapper objectMapper,
                             MeterRegistry meters, long maxJitterSeconds) {
        this.redis = redis;
        this.objectMapper = objectMapper;
        this.meters = meters;
        this.maxJitterSeconds = Math.max(0, maxJitterSeconds);
    }

    public <T> Optional<T> get(String cacheName, String key, Class<T> type) {
        try {
            String raw = redis.opsForValue().get(key);
            if (raw == null) {
                record(cacheName, "miss");
                return Optional.empty();
            }
            T value = objectMapper.readValue(raw, type);
            record(cacheName, "hit");
            return Optional.ofNullable(value);
        } catch (RuntimeException ex) {
            record(cacheName, "error");
            log.warn("Redis read failed for cache={} key={}; falling back to database: {}",
                    cacheName, key, ex.getMessage());
            return Optional.empty();
        }
    }

    public <T> Optional<T> get(String cacheName, String key, TypeReference<T> typeRef) {
        try {
            String raw = redis.opsForValue().get(key);
            if (raw == null) {
                record(cacheName, "miss");
                return Optional.empty();
            }
            T value = objectMapper.readValue(raw, typeRef);
            record(cacheName, "hit");
            return Optional.ofNullable(value);
        } catch (RuntimeException ex) {
            record(cacheName, "error");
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
            record(cacheName, "write_error");
            log.warn("Redis write failed for cache={} key={}: {}", cacheName, key, ex.getMessage());
        }
    }

    public void delete(String key) {
        try {
            redis.delete(key);
        } catch (RuntimeException ex) {
            log.warn("Redis delete failed for key={}: {}", key, ex.getMessage());
        }
    }

    public String getVersion(String versionKey) {
        try {
            String version = redis.opsForValue().get(versionKey);
            return (version == null || version.isBlank()) ? "0" : version;
        } catch (RuntimeException ex) {
            log.warn("Redis version lookup failed for key={}: {}", versionKey, ex.getMessage());
            return null;
        }
    }

    public void bumpVersion(String versionKey) {
        try {
            redis.opsForValue().increment(versionKey);
        } catch (RuntimeException ex) {
            log.warn("Redis version bump failed for key={}: {}", versionKey, ex.getMessage());
        }
    }

    private void record(String cacheName, String outcome) {
        if (meters != null) {
            meters.counter("busbooking.cache.requests", "cache", cacheName, "result", outcome).increment();
        }
    }
}