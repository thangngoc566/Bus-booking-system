package com.example.busbooking.cache;

import com.example.busbooking.business.port.repository.LocationRepository;
import com.example.busbooking.business.port.repository.OperatorRepository;
import com.example.busbooking.business.port.repository.RouteRepository;
import com.example.busbooking.business.port.repository.VehicleRepository;
import com.example.busbooking.domain.enums.OperatorStatus;
import com.example.busbooking.domain.enums.RouteStatus;
import com.example.busbooking.domain.enums.VehicleStatus;
import com.example.busbooking.domain.model.Location;
import com.example.busbooking.domain.model.Operator;
import com.example.busbooking.domain.model.OperatorSummary;
import com.example.busbooking.domain.model.Route;
import com.example.busbooking.domain.model.Vehicle;
import com.example.busbooking.observability.CacheMetricsRecorder;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class CatalogCachingRepositoriesTest {

    private Map<String, String> redisStore;
    private StringRedisTemplate redis;
    private ValueOperations<String, String> valueOps;
    private SimpleMeterRegistry meters;
    private RedisCacheSupport cacheSupport;
    private AfterCommitExecutor afterCommit;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redisStore = new ConcurrentHashMap<>();
        redis = mock(StringRedisTemplate.class);
        valueOps = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(valueOps);
        when(valueOps.get(anyString())).thenAnswer(inv -> redisStore.get(inv.getArgument(0)));
        doAnswer(inv -> {
            redisStore.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(valueOps).set(anyString(), anyString(), any(Duration.class));
        when(valueOps.increment(anyString())).thenAnswer(inv -> {
            String key = inv.getArgument(0);
            long next = Long.parseLong(redisStore.getOrDefault(key, "0")) + 1L;
            redisStore.put(key, Long.toString(next));
            return next;
        });
        when(redis.delete(anyString())).thenAnswer(inv -> redisStore.remove(inv.getArgument(0)) != null);

        meters = new SimpleMeterRegistry();
        cacheSupport = new RedisCacheSupport(
                redis, JsonMapper.builder().build(), new CacheMetricsRecorder(meters), 0);
        afterCommit = new AfterCommitExecutor();
    }

    @Test
    void operatorSearchCachesMissThenHitAndSaveCascadesToVehiclesAndTrips() {
        OperatorRepository delegate = mock(OperatorRepository.class);
        Operator op = new Operator(1L, "Phuong Trang", "HCM", "0900000001",
                "futa@example.com", OperatorStatus.ACTIVE, LocalDateTime.of(2026, 1, 10, 8, 30));
        when(delegate.search("Phuong", OperatorStatus.ACTIVE)).thenReturn(List.of(op));
        when(delegate.save(op)).thenReturn(op);

        CachingOperatorRepository repo = new CachingOperatorRepository(delegate, cacheSupport, afterCommit, 600);

        List<Operator> first = repo.search("Phuong", OperatorStatus.ACTIVE);
        List<Operator> second = repo.search("Phuong", OperatorStatus.ACTIVE);

        assertThat(first).containsExactly(op);
        assertThat(second).containsExactly(op);
        verify(delegate, times(1)).search("Phuong", OperatorStatus.ACTIVE);
        assertThat(meters.counter(CacheMetricsRecorder.CACHE_REQUESTS_METRIC,
                "cache", "operators", "result", "miss").count()).isEqualTo(1.0);
        assertThat(meters.counter(CacheMetricsRecorder.CACHE_REQUESTS_METRIC,
                "cache", "operators", "result", "hit").count()).isEqualTo(1.0);

        // Saving an operator must bump operators, vehicles, and trip-catalog versions
        repo.save(op);
        assertThat(redisStore.get(CacheKeys.OPERATORS_VERSION)).isEqualTo("1");
        assertThat(redisStore.get(CacheKeys.VEHICLES_VERSION)).isEqualTo("1");
        assertThat(redisStore.get(CacheKeys.TRIP_CATALOG_VERSION)).isEqualTo("1");

        // Next read misses because operators version incremented
        repo.search("Phuong", OperatorStatus.ACTIVE);
        verify(delegate, times(2)).search("Phuong", OperatorStatus.ACTIVE);
    }

    @Test
    void operatorWriteChecksAndLockingAlwaysBypassCache() {
        OperatorRepository delegate = mock(OperatorRepository.class);
        Operator op = new Operator(2L, "Mai Linh", "HN", "0900000002",
                "ml@example.com", OperatorStatus.ACTIVE, LocalDateTime.of(2026, 2, 1, 9, 0));
        when(delegate.findByIdForUpdate(2L)).thenReturn(Optional.of(op));
        when(delegate.existsByName("Mai Linh", null)).thenReturn(true);
        when(delegate.existsByEmail("ml@example.com", 9L)).thenReturn(false);
        when(delegate.hasOperationalDependencies(2L)).thenReturn(true);

        CachingOperatorRepository repo = new CachingOperatorRepository(delegate, cacheSupport, afterCommit, 600);

        assertThat(repo.findByIdForUpdate(2L)).contains(op);
        assertThat(repo.existsByName("Mai Linh", null)).isTrue();
        assertThat(repo.existsByEmail("ml@example.com", 9L)).isFalse();
        assertThat(repo.hasOperationalDependencies(2L)).isTrue();
        assertThat(redisStore).isEmpty();
    }

    @Test
    void routeFindByIdAndSearchCacheProperlyAndEvictOnSave() {
        RouteRepository delegate = mock(RouteRepository.class);
        Location hn = new Location(1L, "My Dinh", "Ha Noi", "20 Pham Hung");
        Location dn = new Location(2L, "Da Nang", "Da Nang", "Ton Duc Thang");
        Route route = new Route(10L, hn, dn, 720, RouteStatus.ACTIVE);

        when(delegate.findById(10L)).thenReturn(Optional.of(route));
        when(delegate.findById(999L)).thenReturn(Optional.empty());
        when(delegate.search(1L, 2L, RouteStatus.ACTIVE)).thenReturn(List.of(route));
        when(delegate.save(route)).thenReturn(route);

        CachingRouteRepository repo = new CachingRouteRepository(delegate, cacheSupport, afterCommit, 600);

        // Null id returns empty immediately without touching Redis or delegate
        assertThat(repo.findById(null)).isEmpty();
        verifyNoInteractions(delegate);

        // Missing entity is not cached
        assertThat(repo.findById(999L)).isEmpty();
        assertThat(repo.findById(999L)).isEmpty();
        verify(delegate, times(2)).findById(999L);

        // Existing entity caches after first miss
        assertThat(repo.findById(10L)).contains(route);
        assertThat(repo.findById(10L)).contains(route);
        verify(delegate, times(1)).findById(10L);

        // Search list caches after first miss
        assertThat(repo.search(1L, 2L, RouteStatus.ACTIVE)).containsExactly(route);
        assertThat(repo.search(1L, 2L, RouteStatus.ACTIVE)).containsExactly(route);
        verify(delegate, times(1)).search(1L, 2L, RouteStatus.ACTIVE);

        // Save bumps routes and trip-catalog versions
        repo.save(route);
        assertThat(redisStore.get(CacheKeys.ROUTES_VERSION)).isEqualTo("1");
        assertThat(redisStore.get(CacheKeys.TRIP_CATALOG_VERSION)).isEqualTo("1");

        // Subsequent reads hit DB again under v1
        assertThat(repo.findById(10L)).contains(route);
        assertThat(repo.search(1L, 2L, RouteStatus.ACTIVE)).containsExactly(route);
        verify(delegate, times(2)).findById(10L);
        verify(delegate, times(2)).search(1L, 2L, RouteStatus.ACTIVE);
    }

    @Test
    void routePassThroughMethodsDoNotTouchCache() {
        RouteRepository delegate = mock(RouteRepository.class);
        when(delegate.findByIdForUpdate(10L)).thenReturn(Optional.empty());
        when(delegate.existsByEndpoints(1L, 2L, 3L)).thenReturn(true);
        when(delegate.hasAnyTrips(10L)).thenReturn(true);
        when(delegate.hasOperationalTrips(10L)).thenReturn(false);

        CachingRouteRepository repo = new CachingRouteRepository(delegate, cacheSupport, afterCommit, 600);

        assertThat(repo.findByIdForUpdate(10L)).isEmpty();
        assertThat(repo.existsByEndpoints(1L, 2L, 3L)).isTrue();
        assertThat(repo.hasAnyTrips(10L)).isTrue();
        assertThat(repo.hasOperationalTrips(10L)).isFalse();
        assertThat(redisStore).isEmpty();
    }

    @Test
    void vehicleFindByIdAndSearchCacheProperlyAndEvictOnSave() {
        VehicleRepository delegate = mock(VehicleRepository.class);
        Vehicle vehicle = new Vehicle(5L, new OperatorSummary(1L, "Phuong Trang"),
                "51B-123.45", "SLEEPER", 40, VehicleStatus.ACTIVE,
                LocalDateTime.of(2026, 3, 15, 14, 0));

        when(delegate.findById(5L)).thenReturn(Optional.of(vehicle));
        when(delegate.search("51B", 1L, VehicleStatus.ACTIVE)).thenReturn(List.of(vehicle));
        when(delegate.save(vehicle)).thenReturn(vehicle);

        CachingVehicleRepository repo = new CachingVehicleRepository(delegate, cacheSupport, afterCommit, 300);

        assertThat(repo.findById(null)).isEmpty();
        assertThat(repo.findById(5L)).contains(vehicle);
        assertThat(repo.findById(5L)).contains(vehicle);
        verify(delegate, times(1)).findById(5L);

        assertThat(repo.search("51B", 1L, VehicleStatus.ACTIVE)).containsExactly(vehicle);
        assertThat(repo.search("51B", 1L, VehicleStatus.ACTIVE)).containsExactly(vehicle);
        verify(delegate, times(1)).search("51B", 1L, VehicleStatus.ACTIVE);

        repo.save(vehicle);
        assertThat(redisStore.get(CacheKeys.VEHICLES_VERSION)).isEqualTo("1");
        assertThat(redisStore.get(CacheKeys.TRIP_CATALOG_VERSION)).isEqualTo("1");

        assertThat(repo.findById(5L)).contains(vehicle);
        verify(delegate, times(2)).findById(5L);
    }

    @Test
    void vehiclePassThroughMethodsDoNotTouchCache() {
        VehicleRepository delegate = mock(VehicleRepository.class);
        when(delegate.findByIdForUpdate(5L)).thenReturn(Optional.empty());
        when(delegate.existsByLicensePlate("51B-123.45", null)).thenReturn(true);
        when(delegate.hasAnyTrips(5L)).thenReturn(false);
        when(delegate.hasOperationalTrips(5L)).thenReturn(false);

        CachingVehicleRepository repo = new CachingVehicleRepository(delegate, cacheSupport, afterCommit, 300);

        assertThat(repo.findByIdForUpdate(5L)).isEmpty();
        assertThat(repo.existsByLicensePlate("51B-123.45", null)).isTrue();
        assertThat(repo.hasAnyTrips(5L)).isFalse();
        assertThat(repo.hasOperationalTrips(5L)).isFalse();
        assertThat(redisStore).isEmpty();
    }

    @Test
    void savingLocationCascadesInvalidationToLocationsRoutesAndTripCatalog() {
        LocationRepository delegate = mock(LocationRepository.class);
        Location loc = new Location(1L, "Ben xe Giap Bat", "Ha Noi", "Giai Phong");
        when(delegate.save(loc)).thenReturn(loc);

        CachingLocationRepository repo = new CachingLocationRepository(delegate, cacheSupport, afterCommit, 600);
        repo.save(loc);

        assertThat(redisStore.get(CacheKeys.LOCATIONS_VERSION)).isEqualTo("1");
        assertThat(redisStore.get(CacheKeys.ROUTES_VERSION)).isEqualTo("1");
        assertThat(redisStore.get(CacheKeys.TRIP_CATALOG_VERSION)).isEqualTo("1");
    }

    @Test
    void allThreeCatalogRepositoriesFallbackToDatabaseWhenRedisUnavailable() {
        when(valueOps.get(anyString())).thenThrow(new RuntimeException("Redis down"));

        OperatorRepository opDelegate = mock(OperatorRepository.class);
        RouteRepository routeDelegate = mock(RouteRepository.class);
        VehicleRepository vehicleDelegate = mock(VehicleRepository.class);

        Operator op = new Operator(1L, "Test Op", "HN", "0911111111",
                "t@example.com", OperatorStatus.ACTIVE, LocalDateTime.of(2026, 4, 1, 10, 0));
        Route route = new Route(2L, new Location(1L, "A", "P1", "Addr1"),
                new Location(2L, "B", "P2", "Addr2"), 120, RouteStatus.ACTIVE);
        Vehicle vehicle = new Vehicle(3L, new OperatorSummary(1L, "Test Op"),
                "29A-999.99", "LIMOUSINE", 16, VehicleStatus.ACTIVE, LocalDateTime.of(2026, 4, 1, 10, 0));

        when(opDelegate.search(null, null)).thenReturn(List.of(op));
        when(routeDelegate.findById(2L)).thenReturn(Optional.of(route));
        when(routeDelegate.search(null, null, null)).thenReturn(List.of(route));
        when(vehicleDelegate.findById(3L)).thenReturn(Optional.of(vehicle));
        when(vehicleDelegate.search(null, null, null)).thenReturn(List.of(vehicle));

        CachingOperatorRepository opRepo = new CachingOperatorRepository(opDelegate, cacheSupport, afterCommit, 600);
        CachingRouteRepository routeRepo = new CachingRouteRepository(routeDelegate, cacheSupport, afterCommit, 600);
        CachingVehicleRepository vehicleRepo = new CachingVehicleRepository(vehicleDelegate, cacheSupport, afterCommit, 300);

        assertThat(opRepo.search(null, null)).containsExactly(op);
        assertThat(routeRepo.findById(2L)).contains(route);
        assertThat(routeRepo.search(null, null, null)).containsExactly(route);
        assertThat(vehicleRepo.findById(3L)).contains(vehicle);
        assertThat(vehicleRepo.search(null, null, null)).containsExactly(vehicle);

        assertThat(meters.counter(CacheMetricsRecorder.CACHE_FALLBACKS_METRIC, "cache", "operators").count()).isEqualTo(1.0);
        assertThat(meters.counter(CacheMetricsRecorder.CACHE_FALLBACKS_METRIC, "cache", "routes").count()).isEqualTo(2.0);
        assertThat(meters.counter(CacheMetricsRecorder.CACHE_FALLBACKS_METRIC, "cache", "vehicles").count()).isEqualTo(2.0);
    }

    @Test
    void afterCommitExecutorDefersInvalidationUntilCommitAndSkipsOnRollback() {
        AtomicInteger executed = new AtomicInteger();

        // 1. Committed transaction: deferred until afterCommit fires
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            afterCommit.run(executed::incrementAndGet);
            assertThat(executed.get()).isZero();

            for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
                sync.afterCommit();
            }
            assertThat(executed.get()).isEqualTo(1);
        } finally {
            TransactionSynchronizationManager.clear();
        }

        // 2. Rolled-back transaction: afterCommit never fires -> cache not evicted
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            afterCommit.run(executed::incrementAndGet);
            for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
                sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
            }
            assertThat(executed.get()).isEqualTo(1);
        } finally {
            TransactionSynchronizationManager.clear();
        }

        // 3. Failing invalidation runnable is swallowed safely
        afterCommit.run(() -> {
            throw new RuntimeException("Redis transient failure");
        });
        assertThat(executed.get()).isEqualTo(1);
    }
}