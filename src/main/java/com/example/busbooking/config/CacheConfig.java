package com.example.busbooking.config;

import com.example.busbooking.business.port.cache.CacheInvalidationPublisher;
import com.example.busbooking.business.port.cache.ReadCachePort;
import com.example.busbooking.data.cache.CacheInvalidationListener;
import com.example.busbooking.data.cache.RedisReadCacheAdapter;
import com.example.busbooking.data.cache.SpringCacheInvalidationPublisher;
import com.example.busbooking.security.UserIdentityCache;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.ObjectMapper;

@Configuration
@EnableConfigurationProperties(BusBookingCacheProperties.class)
public class CacheConfig {

    @Bean
    public CacheAdapters cacheAdapters(BusBookingCacheProperties properties,
                                       ObjectProvider<StringRedisTemplate> redisProvider,
                                       ObjectProvider<ObjectMapper> mapperProvider,
                                       ObjectProvider<MeterRegistry> meterProvider) {
        if (properties.isEnabled()) {
            StringRedisTemplate redis = redisProvider.getIfAvailable();
            ObjectMapper mapper = mapperProvider.getIfAvailable();
            if (redis != null && mapper != null) {
                var adapter = new RedisReadCacheAdapter(redis, mapper, properties, meterProvider.getIfAvailable());
                return new CacheAdapters(adapter, adapter);
            }
        }
        return new CacheAdapters(ReadCachePort.noOp(), UserIdentityCache.noOp());
    }

    @Bean
    public ReadCachePort readCachePort(CacheAdapters adapters) {
        return adapters.readCache();
    }

    @Bean
    public UserIdentityCache userIdentityCache(CacheAdapters adapters) {
        return adapters.userCache();
    }

    @Bean
    public CacheInvalidationPublisher cacheInvalidationPublisher(ApplicationEventPublisher events) {
        return new SpringCacheInvalidationPublisher(events);
    }

    @Bean
    public CacheInvalidationListener cacheInvalidationListener(ReadCachePort readCache, UserIdentityCache userCache) {
        return new CacheInvalidationListener(readCache, userCache);
    }

    public record CacheAdapters(ReadCachePort readCache, UserIdentityCache userCache) {}
}
