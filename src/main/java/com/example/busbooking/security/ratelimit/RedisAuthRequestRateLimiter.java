package com.example.busbooking.security.ratelimit;

import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.time.Clock;
import java.util.List;
import java.util.Objects;

public final class RedisAuthRequestRateLimiter extends AuthRequestRateLimiter {
    private static final Logger log = LoggerFactory.getLogger(RedisAuthRequestRateLimiter.class);

    @SuppressWarnings("rawtypes")
    private static final DefaultRedisScript<List> FIXED_WINDOW_SCRIPT = createScript();

    private final StringRedisTemplate redis;
    private final MeterRegistry meters;

    public RedisAuthRequestRateLimiter(AuthRateLimitProperties properties, Clock clock,
                                       StringRedisTemplate redis, MeterRegistry meters) {
        super(properties, clock);
        this.redis = redis;
        this.meters = meters;
    }

    @Override
    public Decision consume(String remoteAddress, String path) {
        int quota = properties().quota(path);
        if (quota <= 0) {
            return new Decision(true, 0);
        }
        String address = Objects.requireNonNullElse(remoteAddress, "unknown");
        String key = "busbooking:rl:" + path + ":" + address;
        long windowSeconds = properties().getWindowSeconds();

        try {
            List<?> result = redis.execute(
                    FIXED_WINDOW_SCRIPT,
                    List.of(key),
                    Long.toString(windowSeconds)
            );
            if (result == null || result.size() < 2) {
                return handleFailure(path, "empty Redis script response");
            }
            long count = ((Number) result.get(0)).longValue();
            long ttl = Math.max(1L, ((Number) result.get(1)).longValue());
            if (count > quota) {
                record(path, "blocked");
                return new Decision(false, ttl);
            }
            record(path, "allowed");
            return new Decision(true, 0);
        } catch (RuntimeException ex) {
            return handleFailure(path, ex.getMessage());
        }
    }

    private Decision handleFailure(String path, String reason) {
        if (properties().isRedisFailOpen()) {
            record(path, "fallback_allow");
            log.warn("Redis rate limit failed for path={}; failing open (allowing request): {}", path, reason);
            return new Decision(true, 0);
        }
        record(path, "fallback_deny");
        log.warn("Redis rate limit failed for path={}; failing closed (blocking request): {}", path, reason);
        return new Decision(false, properties().getWindowSeconds());
    }

    private void record(String path, String result) {
        if (meters != null) {
            meters.counter("busbooking.ratelimit.requests", "endpoint", path, "result", result).increment();
        }
    }

    @SuppressWarnings("rawtypes")
    private static DefaultRedisScript<List> createScript() {
        DefaultRedisScript<List> script = new DefaultRedisScript<>();
        script.setResultType(List.class);
        script.setScriptText("""
                local current = redis.call('INCR', KEYS[1])
                if current == 1 then
                    redis.call('EXPIRE', KEYS[1], ARGV[1])
                end
                local ttl = redis.call('TTL', KEYS[1])
                if ttl < 0 then
                    redis.call('EXPIRE', KEYS[1], ARGV[1])
                    ttl = tonumber(ARGV[1])
                end
                return {current, ttl}
                """);
        return script;
    }
}