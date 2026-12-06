package com.example.busbooking.config;

import com.example.busbooking.business.port.cache.CacheInvalidationPublisher;
import com.example.busbooking.business.port.cache.ReadCachePort;
import com.example.busbooking.data.cache.CacheInvalidationListener;
import com.example.busbooking.data.cache.RedisReadCacheAdapter;
import com.example.busbooking.data.cache.SpringCacheInvalidationPublisher;
import com.example.busbooking.domain.model.Location;
import com.example.busbooking.domain.model.PageRequestSpec;
import com.example.busbooking.domain.model.PageResult;
import com.example.busbooking.domain.model.Trip;
import com.example.busbooking.security.AuthenticatedPrincipal;
import com.example.busbooking.security.UserIdentityCache;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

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
        return new ScopedReadCachePort(adapters.readCache());
    }

    @Bean
    public UserIdentityCache userIdentityCache(CacheAdapters adapters) {
        return new ScopedUserIdentityCache(adapters.userCache());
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

    // Expose single-interface bean proxies so Spring injection never sees duplicate ReadCachePort/UserIdentityCache types.
    private static final class ScopedReadCachePort implements ReadCachePort {
        private final ReadCachePort delegate;

        private ScopedReadCachePort(ReadCachePort delegate) {
            this.delegate = delegate;
        }

        @Override public Optional<List<Location>> getLocations(String normalizedQuery) { return delegate.getLocations(normalizedQuery); }
        @Override public void putLocations(String normalizedQuery, List<Location> locations) { delegate.putLocations(normalizedQuery, locations); }
        @Override public Optional<PageResult<Location>> getLocationsPage(String normalizedQuery, PageRequestSpec page) { return delegate.getLocationsPage(normalizedQuery, page); }
        @Override public void putLocationsPage(String normalizedQuery, PageRequestSpec page, PageResult<Location> result) { delegate.putLocationsPage(normalizedQuery, page, result); }
        @Override public Optional<List<Trip>> getTripSearch(Long originId, Long destinationId, LocalDate departureDate) { return delegate.getTripSearch(originId, destinationId, departureDate); }
        @Override public void putTripSearch(Long originId, Long destinationId, LocalDate departureDate, List<Trip> trips) { delegate.putTripSearch(originId, destinationId, departureDate, trips); }
        @Override public Optional<PageResult<Trip>> getTripSearchPage(Long originId, Long destinationId, LocalDate departureDate, PageRequestSpec page) { return delegate.getTripSearchPage(originId, destinationId, departureDate, page); }
        @Override public void putTripSearchPage(Long originId, Long destinationId, LocalDate departureDate, PageRequestSpec page, PageResult<Trip> result) { delegate.putTripSearchPage(originId, destinationId, departureDate, page, result); }
        @Override public Optional<Trip> getTripDetail(Long tripId) { return delegate.getTripDetail(tripId); }
        @Override public void putTripDetail(Long tripId, Trip trip) { delegate.putTripDetail(tripId, trip); }
        @Override public void evictAllLocations() { delegate.evictAllLocations(); }
        @Override public void evictTripDetail(Long tripId) { delegate.evictTripDetail(tripId); }
        @Override public void evictAllTrips() { delegate.evictAllTrips(); }
    }

    private static final class ScopedUserIdentityCache implements UserIdentityCache {
        private final UserIdentityCache delegate;

        private ScopedUserIdentityCache(UserIdentityCache delegate) {
            this.delegate = delegate;
        }

        @Override public Optional<AuthenticatedPrincipal> get(Long userId) { return delegate.get(userId); }
        @Override public void put(AuthenticatedPrincipal principal) { delegate.put(principal); }
        @Override public void evict(Long userId) { delegate.evict(userId); }
    }
}
