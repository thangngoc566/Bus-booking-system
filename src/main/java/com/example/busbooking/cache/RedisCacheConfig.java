package com.example.busbooking.cache;

import com.example.busbooking.business.port.repository.LocationRepository;
import com.example.busbooking.business.port.repository.OperatorRepository;
import com.example.busbooking.business.port.repository.RoleManagementRepository;
import com.example.busbooking.business.port.repository.RouteRepository;
import com.example.busbooking.business.port.repository.TripRepository;
import com.example.busbooking.business.port.repository.UserRepository;
import com.example.busbooking.business.port.repository.VehicleRepository;
import com.example.busbooking.data.adapter.BusOperatorRepositoryAdapter;
import com.example.busbooking.data.adapter.LocationRepositoryAdapter;
import com.example.busbooking.data.adapter.RoleManagementRepositoryAdapter;
import com.example.busbooking.data.adapter.RouteRepositoryAdapter;
import com.example.busbooking.data.adapter.TripRepositoryAdapter;
import com.example.busbooking.data.adapter.UserRepositoryAdapter;
import com.example.busbooking.data.adapter.VehicleRepositoryAdapter;
import com.example.busbooking.observability.CacheMetricsRecorder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Duration;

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
            ObjectProvider<CacheMetricsRecorder> meters,
            CacheProperties properties) {
        CacheProperties.Cache cacheConfig = properties.getCache();
        RedisFailureCircuit circuit = new RedisFailureCircuit(
                cacheConfig.getCircuitFailureThreshold(),
                Duration.ofSeconds(cacheConfig.getCircuitCooldownSeconds()),
                Clock.systemUTC()
        );
        return new RedisCacheSupport(
                redis,
                objectMapper,
                meters.getIfAvailable(),
                cacheConfig.getTtlJitterSeconds(),
                circuit,
                new SingleFlightCoalescer()
        );
    }

    @Bean
    @Primary
    @ConditionalOnProperty(name = "app.redis.enabled", havingValue = "true", matchIfMissing = true)
    public LocationRepository cachingLocationRepository(
            LocationRepositoryAdapter delegate,
            RedisCacheSupport cache,
            AfterCommitExecutor afterCommit,
            CacheProperties properties) {
        return new CachingLocationRepository(delegate, cache, afterCommit,
                properties.getCache().getLocationsTtlSeconds());
    }

    @Bean
    @Primary
    @ConditionalOnProperty(name = "app.redis.enabled", havingValue = "true", matchIfMissing = true)
    public TripRepository cachingTripRepository(
            TripRepositoryAdapter delegate,
            RedisCacheSupport cache,
            AfterCommitExecutor afterCommit,
            CacheProperties properties) {
        return new CachingTripRepository(delegate, cache, afterCommit,
                properties.getCache().getTripDetailTtlSeconds(),
                properties.getCache().getTripSearchTtlSeconds());
    }

    @Bean
    @Primary
    @ConditionalOnProperty(name = "app.redis.enabled", havingValue = "true", matchIfMissing = true)
    public UserRepository cachingUserRepository(
            UserRepositoryAdapter delegate,
            RedisCacheSupport cache,
            AfterCommitExecutor afterCommit,
            CacheProperties properties) {
        return new CachingUserRepository(delegate, cache, afterCommit,
                properties.getCache().getAuthUserTtlSeconds());
    }

    @Bean
    @Primary
    @ConditionalOnProperty(name = "app.redis.enabled", havingValue = "true", matchIfMissing = true)
    public RoleManagementRepository cachingRoleManagementRepository(
            RoleManagementRepositoryAdapter delegate,
            RedisCacheSupport cache,
            AfterCommitExecutor afterCommit) {
        return new CachingRoleManagementRepository(delegate, cache, afterCommit);
    }

    @Bean
    @Primary
    @ConditionalOnProperty(name = "app.redis.enabled", havingValue = "true", matchIfMissing = true)
    public RouteRepository cachingRouteRepository(
            RouteRepositoryAdapter delegate,
            RedisCacheSupport cache,
            AfterCommitExecutor afterCommit,
            CacheProperties properties) {
        return new CachingRouteRepository(delegate, cache, afterCommit,
                properties.getCache().getRoutesTtlSeconds());
    }

    @Bean
    @Primary
    @ConditionalOnProperty(name = "app.redis.enabled", havingValue = "true", matchIfMissing = true)
    public VehicleRepository cachingVehicleRepository(
            VehicleRepositoryAdapter delegate,
            RedisCacheSupport cache,
            AfterCommitExecutor afterCommit,
            CacheProperties properties) {
        return new CachingVehicleRepository(delegate, cache, afterCommit,
                properties.getCache().getVehiclesTtlSeconds());
    }

    @Bean
    @Primary
    @ConditionalOnProperty(name = "app.redis.enabled", havingValue = "true", matchIfMissing = true)
    public OperatorRepository cachingOperatorRepository(
            BusOperatorRepositoryAdapter delegate,
            RedisCacheSupport cache,
            AfterCommitExecutor afterCommit,
            CacheProperties properties) {
        return new CachingOperatorRepository(delegate, cache, afterCommit,
                properties.getCache().getOperatorsTtlSeconds());
    }
}