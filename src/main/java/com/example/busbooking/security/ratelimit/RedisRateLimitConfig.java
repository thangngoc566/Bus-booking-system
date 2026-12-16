package com.example.busbooking.security.ratelimit;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Clock;

@Configuration
public class RedisRateLimitConfig {

    @Bean
    @Primary
    @ConditionalOnProperty(name = "app.redis.enabled", havingValue = "true", matchIfMissing = true)
    public AuthRequestRateLimiter redisAuthRequestRateLimiter(
            AuthRateLimitProperties properties,
            Clock clock,
            StringRedisTemplate redis,
            ObjectProvider<MeterRegistry> meters) {
        return new RedisAuthRequestRateLimiter(properties, clock, redis, meters.getIfAvailable());
    }
}