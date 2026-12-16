package com.example.busbooking.cache;

import com.example.busbooking.observability.CacheMetricsRecorder;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

public final class RedisCacheSupport {
    private static final Logger log = LoggerFactory.getLogger(RedisCacheSupport.class);

    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;
    private final CacheMetricsRecorder metrics;
    private final long maxJitterSeconds;
    private final RedisFailureCircuit circuit;
    private final SingleFlightCoalescer singleFlight;

    public RedisCacheSupport(StringRedisTemplate redis, ObjectMapper objectMapper,
                             CacheMetricsRecorder metrics, long maxJitterSeconds) {
        this(redis, objectMapper, metrics, maxJitterSeconds,
                RedisFailureCircuit.disabled(), new SingleFlightCoalescer());
    }

    public RedisCacheSupport(StringRedisTemplate redis, ObjectMapper objectMapper,
                             MeterRegistry meters, long maxJitterSeconds) {
        this(redis, objectMapper, meters != null ? new CacheMetricsRecorder(meters) : null, maxJitterSeconds);
    }

    public RedisCacheSupport(StringRedisTemplate redis, ObjectMapper objectMapper,
                             CacheMetricsRecorder metrics, long maxJitterSeconds,
                             RedisFailureCircuit circuit, SingleFlightCoalescer singleFlight) {
        this.redis = redis;
        this.objectMapper = objectMapper;
        this.metrics = metrics;
        this.maxJitterSeconds = Math.max(0, maxJitterSeconds);
        this.circuit = Objects.requireNonNullElseGet(circuit, RedisFailureCircuit::disabled);
        this.singleFlight = Objects.requireNonNullElseGet(singleFlight, SingleFlightCoalescer::new);
    }

    public <T> Optional<T> get(String cacheName, String key, Class<T> type) {
        if (!circuit.allowRequest()) {
            recordFallback(cacheName);
            return Optional.empty();
        }
        String raw;
        try {
            raw = redis.opsForValue().get(key);
            circuit.recordSuccess();
        } catch (RuntimeException ex) {
            circuit.recordFailure();
            recordFallback(cacheName);
            log.warn("Redis read failed for cache={} key={}; falling back to database: {}",
                    cacheName, key, ex.getMessage());
            return Optional.empty();
        }
        if (raw == null) {
            recordMiss(cacheName);
            return Optional.empty();
        }
        try {
            T value = objectMapper.readValue(raw, type);
            if (value == null) {
                recordMiss(cacheName);
                return Optional.empty();
            }
            recordHit(cacheName);
            return Optional.of(value);
        } catch (JacksonException ex) {
            recordFallback(cacheName);
            log.warn("Corrupted cache payload for cache={} key={}; evicting and falling back: {}",
                    cacheName, key, ex.getMessage());
            evictCorruptedKey(key);
            return Optional.empty();
        }
    }

    public <T> Optional<T> get(String cacheName, String key, TypeReference<T> typeRef) {
        if (!circuit.allowRequest()) {
            recordFallback(cacheName);
            return Optional.empty();
        }
        String raw;
        try {
            raw = redis.opsForValue().get(key);
            circuit.recordSuccess();
        } catch (RuntimeException ex) {
            circuit.recordFailure();
            recordFallback(cacheName);
            log.warn("Redis read failed for cache={} key={}; falling back to database: {}",
                    cacheName, key, ex.getMessage());
            return Optional.empty();
        }
        if (raw == null) {
            recordMiss(cacheName);
            return Optional.empty();
        }
        try {
            T value = objectMapper.readValue(raw, typeRef);
            if (value == null) {
                recordMiss(cacheName);
                return Optional.empty();
            }
            recordHit(cacheName);
            return Optional.of(value);
        } catch (JacksonException ex) {
            recordFallback(cacheName);
            log.warn("Corrupted cache payload for cache={} key={}; evicting and falling back: {}",
                    cacheName, key, ex.getMessage());
            evictCorruptedKey(key);
            return Optional.empty();
        }
    }

    public <T> T getOrLoad(String cacheName, String key, Class<T> type,
                           long baseTtlSeconds, Supplier<T> loader) {
        Optional<T> cached = get(cacheName, key, type);
        if (cached.isPresent()) {
            return cached.get();
        }
        return singleFlight.execute(key, () -> {
            T fresh = loader.get();
            if (fresh != null) {
                put(cacheName, key, fresh, baseTtlSeconds);
            }
            return fresh;
        });
    }

    public <T> T getOrLoad(String cacheName, String key, TypeReference<T> typeRef,
                           long baseTtlSeconds, Supplier<T> loader) {
        Optional<T> cached = get(cacheName, key, typeRef);
        if (cached.isPresent()) {
            return cached.get();
        }
        return singleFlight.execute(key, () -> {
            T fresh = loader.get();
            if (fresh != null) {
                put(cacheName, key, fresh, baseTtlSeconds);
            }
            return fresh;
        });
    }

    public <T> Optional<T> getOrLoadOptional(String cacheName, String key, Class<T> type,
                                             long baseTtlSeconds, Supplier<Optional<T>> loader) {
        Optional<T> cached = get(cacheName, key, type);
        if (cached.isPresent()) {
            return cached;
        }
        return singleFlight.execute(key, () -> {
            Optional<T> fresh = loader.get();
            fresh.ifPresent(value -> put(cacheName, key, value, baseTtlSeconds));
            return fresh;
        });
    }

    public void put(String cacheName, String key, Object value, long baseTtlSeconds) {
        if (value == null || baseTtlSeconds <= 0) {
            return;
        }
        if (!circuit.allowRequest()) {
            recordFallback(cacheName);
            return;
        }
        String json;
        try {
            json = objectMapper.writeValueAsString(value);
        } catch (JacksonException ex) {
            recordFallback(cacheName);
            log.warn("Redis serialization failed for cache={} key={}: {}", cacheName, key, ex.getMessage());
            return;
        }
        try {
            long jitter = maxJitterSeconds > 0
                    ? ThreadLocalRandom.current().nextLong(maxJitterSeconds + 1)
                    : 0;
            redis.opsForValue().set(key, json, Duration.ofSeconds(baseTtlSeconds + jitter));
            circuit.recordSuccess();
        } catch (RuntimeException ex) {
            circuit.recordFailure();
            recordFallback(cacheName);
            log.warn("Redis write failed for cache={} key={}: {}", cacheName, key, ex.getMessage());
        }
    }

    public void delete(String key) {
        if (!circuit.allowRequest()) {
            recordFallbackForKey(key);
            return;
        }
        try {
            redis.delete(key);
            circuit.recordSuccess();
            recordEvictionForKey(key);
        } catch (RuntimeException ex) {
            circuit.recordFailure();
            recordFallbackForKey(key);
            log.warn("Redis delete failed for key={}: {}", key, ex.getMessage());
        }
    }

    public String getVersion(String versionKey) {
        if (!circuit.allowRequest()) {
            recordFallbackForKey(versionKey);
            return null;
        }
        try {
            String version = redis.opsForValue().get(versionKey);
            circuit.recordSuccess();
            return (version == null || version.isBlank()) ? "0" : version;
        } catch (RuntimeException ex) {
            circuit.recordFailure();
            recordFallbackForKey(versionKey);
            log.warn("Redis version lookup failed for key={}: {}", versionKey, ex.getMessage());
            return null;
        }
    }

    public void bumpVersion(String versionKey) {
        if (!circuit.allowRequest()) {
            recordFallbackForKey(versionKey);
            return;
        }
        try {
            redis.opsForValue().increment(versionKey);
            circuit.recordSuccess();
            recordEvictionForKey(versionKey);
        } catch (RuntimeException ex) {
            circuit.recordFailure();
            recordFallbackForKey(versionKey);
            log.warn("Redis version bump failed for key={}: {}", versionKey, ex.getMessage());
        }
    }

    RedisFailureCircuit circuit() {
        return circuit;
    }

    SingleFlightCoalescer singleFlight() {
        return singleFlight;
    }

    private void evictCorruptedKey(String key) {
        try {
            redis.delete(key);
        } catch (RuntimeException ignored) {
            // Best-effort cleanup of corrupted entry; read already fell back to DB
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
        if (key.contains(":op:") || key.contains(":v:operators")) {
            return "operators";
        }
        if (key.contains(":route:") || key.contains(":v:routes")) {
            return "routes";
        }
        if (key.contains(":veh:") || key.contains(":v:vehicles")) {
            return "vehicles";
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