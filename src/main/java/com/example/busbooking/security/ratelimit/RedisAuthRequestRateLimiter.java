package com.example.busbooking.security.ratelimit;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.util.List;
import java.util.Objects;

public final class RedisAuthRequestRateLimiter implements AuthRateLimiter {
    private static final Logger log = LoggerFactory.getLogger(RedisAuthRequestRateLimiter.class);
    private static final String KEY_PREFIX = "busbooking:ratelimit:";
    private static final DefaultRedisScript<List> CONSUME_SCRIPT = createConsumeScript();

    private final AuthRateLimitProperties properties;
    private final StringRedisTemplate redis;
    private final AuthRateLimiter fallback;
    private final MeterRegistry meters;

    public RedisAuthRequestRateLimiter(AuthRateLimitProperties properties,
                                         StringRedisTemplate redis,
                                         AuthRateLimiter fallback,
                                         MeterRegistry meters) {
        properties.validate();
        this.properties = properties;
        this.redis = Objects.requireNonNull(redis, "StringRedisTemplate is required");
        this.fallback = Objects.requireNonNull(fallback, "Fallback limiter is required");
        this.meters = meters != null ? meters : new SimpleMeterRegistry();
    }

    @Override
    public AuthRequestRateLimiter.Decision consume(String remoteAddress, String path) {
        int quota = properties.quota(path);
        if (quota == 0) {
            return new AuthRequestRateLimiter.Decision(true, 0);
        }
        String normalizedAddr = Objects.requireNonNullElse(remoteAddress, "unknown");
        String key = KEY_PREFIX + path + ":" + normalizedAddr;
        try {
            @SuppressWarnings("unchecked")
            List<Object> result = redis.execute(
                    CONSUME_SCRIPT,
                    List.of(key),
                    Long.toString(properties.getWindowSeconds())
            );
            if (result == null || result.size() < 2) {
                return fallbackWithMetric(remoteAddress, path, "empty_lua_result");
            }
            long count = toLong(result.get(0));
            long ttl = Math.max(1L, toLong(result.get(1)));
            if (count > quota) {
                meters.counter("busbooking.ratelimit.decisions", "store", "redis", "outcome", "rejected").increment();
                return new AuthRequestRateLimiter.Decision(false, ttl);
            }
            meters.counter("busbooking.ratelimit.decisions", "store", "redis", "outcome", "allowed").increment();
            return new AuthRequestRateLimiter.Decision(true, 0);
        } catch (Exception ex) {
            return fallbackWithMetric(remoteAddress, path, ex.getClass().getSimpleName());
        }
    }

    private AuthRequestRateLimiter.Decision fallbackWithMetric(String remoteAddress, String path, String reason) {
        meters.counter("busbooking.ratelimit.fallback", "reason", reason).increment();
        log.warn("Redis rate limiter fallback activated (reason={}): using local limiter", reason);
        return fallback.consume(remoteAddress, path);
    }

    private static long toLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        return Long.parseLong(String.valueOf(value));
    }

    private static DefaultRedisScript<List> createConsumeScript() {
        DefaultRedisScript<List> script = new DefaultRedisScript<>();
        script.setScriptText("""
                local current = redis.call('INCR', KEYS[1])
                if current == 1 then
                    redis.call('EXPIRE', KEYS[1], tonumber(ARGV[1]))
                end
                local ttl = redis.call('TTL', KEYS[1])
                if ttl < 1 then
                    ttl = tonumber(ARGV[1])
                    redis.call('EXPIRE', KEYS[1], ttl)
                end
                return {current, ttl}
                """);
        script.setResultType(List.class);
        return script;
    }
}
