package com.example.busbooking.cache;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.ObjectMapper;

@Configuration
@EnableConfigurationProperties(CacheProperties.class)
public class RedisCacheConfig {

    @Bean
    public AfterCommitExecutor afterCommitExecutor() {
        return new AfterCommitExecutor();
    }

    @Bean
    @ConditionalOnProperty(name = "app.redis.enabled", havingValue = "true", matchIfMissing = true)
    public RedisCacheSupport redisCacheSupport(
            StringRedisTemplate redis,
            ObjectMapper objectMapper,
            ObjectProvider<MeterRegistry> meters,
            CacheProperties properties) {
        return new RedisCacheSupport(
                redis,
                objectMapper,
                meters.getIfAvailable(),
                properties.getCache().getTtlJitterSeconds()
        );
    }
}