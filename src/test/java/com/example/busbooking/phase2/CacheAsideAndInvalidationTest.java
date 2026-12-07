package com.example.busbooking.phase2;

import com.example.busbooking.business.command.SaveLocationCommand;
import com.example.busbooking.business.port.cache.CacheInvalidationPublisher;
import com.example.busbooking.business.port.cache.ReadCachePort;
import com.example.busbooking.business.port.repository.BookingRepository;
import com.example.busbooking.business.port.repository.LocationRepository;
import com.example.busbooking.business.port.repository.RouteRepository;
import com.example.busbooking.business.port.repository.TripRepository;
import com.example.busbooking.business.port.repository.UserRepository;
import com.example.busbooking.business.port.repository.VehicleRepository;
import com.example.busbooking.business.port.resilience.BulkheadExecutor;
import com.example.busbooking.business.service.LocationService;
import com.example.busbooking.business.service.TripService;
import com.example.busbooking.config.CacheConfig;
import com.example.busbooking.data.cache.CacheInvalidationEvents;
import com.example.busbooking.data.cache.CacheInvalidationListener;
import com.example.busbooking.domain.enums.RoleName;
import com.example.busbooking.domain.enums.TripStatus;
import com.example.busbooking.domain.enums.UserStatus;
import com.example.busbooking.domain.model.Location;
import com.example.busbooking.domain.model.Role;
import com.example.busbooking.domain.model.Trip;
import com.example.busbooking.domain.model.User;
import com.example.busbooking.security.AuthenticatedPrincipal;
import com.example.busbooking.security.CurrentUserLoader;
import com.example.busbooking.security.UserIdentityCache;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CacheAsideAndInvalidationTest {

    @Test
    void locationService_usesCacheAsideAndPublishesInvalidationOnWrites() {
        LocationRepository repo = mock(LocationRepository.class);
        ReadCachePort cache = mock(ReadCachePort.class);
        CacheInvalidationPublisher invalidation = mock(CacheInvalidationPublisher.class);
        LocationService service = new LocationService(repo, cache, invalidation);

        Location sample = new Location(1L, "My Dinh", "Ha Noi", "Pham Hung");
        when(cache.getLocations("Ha Noi")).thenReturn(Optional.of(List.of(sample)));

        List<Location> hit = service.search("  Ha Noi  ");
        assertEquals(1, hit.size());
        verify(repo, never()).search(any());

        when(cache.getLocations("Da Nang")).thenReturn(Optional.empty());
        when(repo.search("Da Nang")).thenReturn(List.of(sample));
        service.search("Da Nang");
        verify(cache).putLocations("Da Nang", List.of(sample));

        when(repo.existsByIdentity("Giap Bat", "Ha Noi", "Giai Phong", null)).thenReturn(false);
        when(repo.save(any())).thenReturn(sample);
        service.create(new SaveLocationCommand("Giap Bat", "Ha Noi", "Giai Phong"));
        verify(invalidation).invalidateLocations();
    }

    @Test
    void tripService_cachesDetailAndSearchAndInvalidatesOnMutations() {
        TripRepository trips = mock(TripRepository.class);
        RouteRepository routes = mock(RouteRepository.class);
        VehicleRepository vehicles = mock(VehicleRepository.class);
        BookingRepository bookings = mock(BookingRepository.class);
        ReadCachePort cache = mock(ReadCachePort.class);
        CacheInvalidationPublisher invalidation = mock(CacheInvalidationPublisher.class);

        TripService service = new TripService(trips, routes, vehicles, bookings, cache, invalidation, BulkheadExecutor.noOp());
        Trip trip = new Trip(7L, 1L, 1L,
                LocalDateTime.of(2027, 5, 1, 8, 0),
                LocalDateTime.of(2027, 5, 1, 11, 0),
                new BigDecimal("200000"), 25, TripStatus.SCHEDULED);

        when(cache.getTripDetail(7L)).thenReturn(Optional.of(trip));
        assertEquals(7L, service.getTripById(7L).getId());
        verify(trips, never()).findById(7L);

        when(cache.getTripDetail(8L)).thenReturn(Optional.empty());
        when(trips.findById(8L)).thenReturn(Optional.of(trip));
        service.getTripById(8L);
        verify(cache).putTripDetail(8L, trip);

        when(trips.findByIdForUpdate(7L)).thenReturn(Optional.of(trip));
        when(bookings.countConfirmedSeats(7L)).thenReturn(0L);
        when(trips.save(any())).thenReturn(trip);
        service.cancel(7L);
        verify(invalidation).invalidateTrip(7L);
    }

    @Test
    void cacheInvalidationListener_routesAfterCommitEventsToCachePorts() {
        ReadCachePort readCache = mock(ReadCachePort.class);
        UserIdentityCache userCache = mock(UserIdentityCache.class);
        CacheInvalidationListener listener = new CacheInvalidationListener(readCache, userCache);

        listener.onLocationsInvalidated(new CacheInvalidationEvents.LocationsInvalidatedEvent());
        listener.onTripInvalidated(new CacheInvalidationEvents.TripInvalidatedEvent(42L));
        listener.onAllTripsInvalidated(new CacheInvalidationEvents.AllTripsInvalidatedEvent());
        listener.onUserIdentityInvalidated(new CacheInvalidationEvents.UserIdentityInvalidatedEvent(99L));

        verify(readCache).evictAllLocations();
        verify(readCache).evictTripDetail(42L);
        verify(readCache).evictAllTrips();
        verify(userCache).evict(99L);
    }

    @Test
    void currentUserLoader_usesIdentityCacheOnHitAndPopulatesOnMiss() {
        UserRepository users = mock(UserRepository.class);
        UserIdentityCache identityCache = mock(UserIdentityCache.class);
        CurrentUserLoader loader = new CurrentUserLoader(users, identityCache);

        AuthenticatedPrincipal cachedPrincipal = new AuthenticatedPrincipal(5L, "user@test.local", RoleName.USER);
        when(identityCache.get(5L)).thenReturn(Optional.of(cachedPrincipal));
        assertEquals(cachedPrincipal, loader.loadById(5L));
        verify(users, never()).findById(5L);

        User activeUser = new User(6L, "Tester", "t6@test.local", "hash", "0901234567",
                new Role(1L, RoleName.USER), UserStatus.ACTIVE, true, Instant.now(), Instant.now());
        when(identityCache.get(6L)).thenReturn(Optional.empty());
        when(users.findById(6L)).thenReturn(Optional.of(activeUser));

        AuthenticatedPrincipal loaded = loader.loadById(6L);
        assertEquals(6L, loaded.userId());
        verify(identityCache).put(loaded);
    }

    @Test
    void cacheConfig_resolvesDistinctBeansWhenRedisCacheEnabled() {
        try (AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext()) {
            ctx.getEnvironment().getPropertySources().addFirst(
                    new MapPropertySource("testCacheProps", Map.of("busbooking.cache.enabled", "true")));
            ctx.registerBean("stringRedisTemplate", StringRedisTemplate.class, () -> mock(StringRedisTemplate.class));
            ctx.registerBean("objectMapper", ObjectMapper.class, () -> new ObjectMapper());
            ctx.registerBean("meterRegistry", MeterRegistry.class, () -> new SimpleMeterRegistry());
            ctx.register(CacheConfig.class);
            ctx.refresh();

            ReadCachePort readCache = ctx.getBean(ReadCachePort.class);
            UserIdentityCache userCache = ctx.getBean(UserIdentityCache.class);
            CacheInvalidationListener listener = ctx.getBean(CacheInvalidationListener.class);

            assertNotNull(readCache);
            assertNotNull(userCache);
            assertNotNull(listener);
            assertFalse(readCache instanceof UserIdentityCache);
            assertFalse(userCache instanceof ReadCachePort);
        }
    }
}
