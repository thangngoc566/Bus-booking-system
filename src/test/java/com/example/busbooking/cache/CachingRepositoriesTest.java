package com.example.busbooking.cache;

import com.example.busbooking.domain.model.PageQuery;
import com.example.busbooking.domain.model.PageResult;
import com.example.busbooking.business.port.repository.LocationRepository;
import com.example.busbooking.business.port.repository.RoleManagementRepository;
import com.example.busbooking.business.port.repository.TripRepository;
import com.example.busbooking.business.port.repository.UserRepository;
import com.example.busbooking.domain.enums.RoleName;
import com.example.busbooking.domain.enums.TripStatus;
import com.example.busbooking.domain.enums.UserStatus;
import com.example.busbooking.domain.model.Location;
import com.example.busbooking.domain.model.Role;
import com.example.busbooking.domain.model.RouteSummary;
import com.example.busbooking.domain.model.Trip;
import com.example.busbooking.domain.model.User;
import com.example.busbooking.domain.model.VehicleSummary;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CachingRepositoriesTest {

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

        when(valueOps.get(anyString())).thenAnswer(inv -> redisStore.get(inv.getArgument(0, String.class)));
        doAnswer(inv -> {
            redisStore.put(inv.getArgument(0, String.class), inv.getArgument(1, String.class));
            return null;
        }).when(valueOps).set(anyString(), anyString(), any(Duration.class));
        when(valueOps.increment(anyString())).thenAnswer(inv -> {
            String key = inv.getArgument(0, String.class);
            long next = Long.parseLong(redisStore.getOrDefault(key, "0")) + 1;
            redisStore.put(key, Long.toString(next));
            return next;
        });
        when(redis.delete(anyString())).thenAnswer(inv -> redisStore.remove(inv.getArgument(0, String.class)) != null);

        meters = new SimpleMeterRegistry();
        ObjectMapper objectMapper = JsonMapper.builder().build();
        cacheSupport = new RedisCacheSupport(redis, objectMapper, meters, 0);
        afterCommit = new AfterCommitExecutor();
    }

    @AfterEach
    void cleanTransactionSync() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);
        TransactionSynchronizationManager.setCurrentTransactionReadOnly(false);
    }

    @Test
    void locationCacheServesHitAndInvalidatesOnSave() {
        LocationRepository delegate = mock(LocationRepository.class);
        Location hanoi = new Location(1L, "Ben xe My Dinh", "Ha Noi", "20 Pham Hung");
        Location updated = new Location(1L, "Ben xe My Dinh Moi", "Ha Noi", "20 Pham Hung");
        when(delegate.search("")).thenReturn(List.of(hanoi), List.of(updated));
        when(delegate.save(updated)).thenReturn(updated);

        var repo = new CachingLocationRepository(delegate, cacheSupport, afterCommit, 600);

        assertThat(repo.search("")).containsExactly(hanoi);
        assertThat(repo.search("")).containsExactly(hanoi);
        verify(delegate, times(1)).search("");
        assertThat(meters.counter("busbooking.cache.requests", "cache", "locations", "result", "miss").count()).isEqualTo(1.0);
        assertThat(meters.counter("busbooking.cache.requests", "cache", "locations", "result", "hit").count()).isEqualTo(1.0);

        repo.save(updated);

        assertThat(repo.search("")).containsExactly(updated);
        verify(delegate, times(2)).search("");
    }

    @Test
    void tripCacheEvictsOnlyAfterCommitAndNeverCachesLockingRead() {
        TripRepository delegate = mock(TripRepository.class);
        Trip tripBefore = sampleTrip(10L, 20);
        Trip tripAfter = sampleTrip(10L, 19);
        LocalDate date = LocalDate.of(2026, 11, 10);

        when(delegate.findById(10L)).thenReturn(Optional.of(tripBefore), Optional.of(tripAfter));
        when(delegate.findByIdForUpdate(10L)).thenReturn(Optional.of(tripBefore));
        when(delegate.search(1L, 2L, date)).thenReturn(List.of(tripBefore), List.of(tripAfter));
        when(delegate.updateAvailableSeats(10L, -1)).thenReturn(true);

        var repo = new CachingTripRepository(delegate, cacheSupport, afterCommit, 60, 30);

        // Prime detail and search caches
        assertThat(repo.findById(10L)).isPresent().get()
                .usingRecursiveComparison().isEqualTo(tripBefore);
        assertThat(repo.findById(10L)).isPresent().get()
                .usingRecursiveComparison().isEqualTo(tripBefore);
        assertThat(repo.search(1L, 2L, date)).hasSize(1);
        verify(delegate, times(1)).findById(10L);
        verify(delegate, times(1)).search(1L, 2L, date);

        // Locking read always bypasses cache
        repo.findByIdForUpdate(10L);
        repo.findByIdForUpdate(10L);
        verify(delegate, times(2)).findByIdForUpdate(10L);

        // Simulate active booking transaction: cache must NOT evict before commit
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        assertThat(repo.updateAvailableSeats(10L, -1)).isTrue();

        // Still cached before commit (prevents stale re-population race)
        assertThat(repo.findById(10L).orElseThrow().getAvailableSeats()).isEqualTo(20);
        verify(delegate, times(1)).findById(10L);

        // Commit transaction -> triggers afterCommit eviction
        List<TransactionSynchronization> syncs = TransactionSynchronizationManager.getSynchronizations();
        syncs.forEach(TransactionSynchronization::afterCommit);
        TransactionSynchronizationManager.clearSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(false);

        assertThat(repo.findById(10L).orElseThrow().getAvailableSeats()).isEqualTo(19);
        assertThat(repo.search(1L, 2L, date).getFirst().getAvailableSeats()).isEqualTo(19);
        verify(delegate, times(2)).findById(10L);
        verify(delegate, times(2)).search(1L, 2L, date);
    }

    @Test
    void authUserCacheRedactsPasswordAndEvictsOnRoleChange() {
        UserRepository userDelegate = mock(UserRepository.class);
        RoleManagementRepository roleDelegate = mock(RoleManagementRepository.class);

        User activeUser = new User(7L, "Nguyen Van A", "a@example.com", "$2a$10$secretBcryptHashValue",
                "0901234567", new Role(1L, RoleName.USER), UserStatus.ACTIVE, true,
                Instant.parse("2026-10-01T00:00:00Z"), Instant.parse("2026-10-01T00:00:00Z"));
        User promotedUser = new User(7L, "Nguyen Van A", "a@example.com", "$2a$10$secretBcryptHashValue",
                "0901234567", new Role(2L, RoleName.ADMIN), UserStatus.ACTIVE, true,
                Instant.parse("2026-10-01T00:00:00Z"), Instant.parse("2026-10-02T00:00:00Z"));

        when(userDelegate.findById(7L)).thenReturn(Optional.of(activeUser), Optional.of(promotedUser));
        when(roleDelegate.changeRole(1L, 7L, RoleName.ADMIN)).thenReturn(promotedUser);

        var cachingUsers = new CachingUserRepository(userDelegate, cacheSupport, afterCommit, 180);
        var cachingRoles = new CachingRoleManagementRepository(roleDelegate, cacheSupport, afterCommit);

        // First call populates Redis; second call hits Redis
        assertThat(cachingUsers.findById(7L).orElseThrow().getRole().getName()).isEqualTo(RoleName.USER);
        User fromCache = cachingUsers.findById(7L).orElseThrow();
        assertThat(fromCache.getRole().getName()).isEqualTo(RoleName.USER);
        verify(userDelegate, times(1)).findById(7L);

        // Ensure real password hash is never written to Redis
        String rawJson = redisStore.get(CacheKeys.authUser(7L));
        assertThat(rawJson).isNotNull();
        assertThat(rawJson).doesNotContain("secretBcryptHashValue");

        // Role change evicts cached user
        cachingRoles.changeRole(1L, 7L, RoleName.ADMIN);
        assertThat(cachingUsers.findById(7L).orElseThrow().getRole().getName()).isEqualTo(RoleName.ADMIN);
        verify(userDelegate, times(2)).findById(7L);
    }

    @Test
    void cacheFallsBackToDatabaseWhenRedisIsUnavailable() {
        when(valueOps.get(anyString())).thenThrow(new RedisConnectionFailureException("Redis down"));
        TripRepository delegate = mock(TripRepository.class);
        Trip trip = sampleTrip(99L, 12);
        when(delegate.findById(99L)).thenReturn(Optional.of(trip));

        var repo = new CachingTripRepository(delegate, cacheSupport, afterCommit, 60, 30);

        Optional<Trip> result = repo.findById(99L);
        assertThat(result).contains(trip);
        verify(delegate, times(1)).findById(99L);
    }

    private Trip sampleTrip(Long id, int seats) {
        return new Trip(
                id, 1L, 2L,
                LocalDateTime.of(2026, 11, 10, 8, 0),
                LocalDateTime.of(2026, 11, 10, 11, 0),
                new BigDecimal("150000.00"),
                seats,
                TripStatus.SCHEDULED,
                new RouteSummary("Ben xe My Dinh", "Ben xe Hai Phong", 120),
                new VehicleSummary("BUS", 40, "Hoang Long Express")
        );
    }

    @Test
    void paginatedTripSearchCachesPerPageAndEvictsAfterCommitOnDeductSeats() {
        TripRepository delegate = mock(TripRepository.class);
        Trip trip1 = sampleTrip(10L, 20);
        Trip trip2 = sampleTrip(11L, 15);
        Trip trip1After = sampleTrip(10L, 18);
        LocalDate date = LocalDate.of(2026, 11, 10);
        PageQuery page0 = new PageQuery(0, 1);
        PageQuery page1 = new PageQuery(1, 1);

        PageResult<Trip> page0Before = PageResult.of(List.of(trip1), page0, 2L);
        PageResult<Trip> page1Before = PageResult.of(List.of(trip2), page1, 2L);
        PageResult<Trip> page0After = PageResult.of(List.of(trip1After), page0, 2L);

        when(delegate.findById(10L)).thenReturn(Optional.of(trip1), Optional.of(trip1After));
        when(delegate.search(1L, 2L, date, page0)).thenReturn(page0Before, page0After);
        when(delegate.search(1L, 2L, date, page1)).thenReturn(page1Before);
        when(delegate.deductSeatsIfScheduled(10L, 99)).thenReturn(Optional.empty());
        when(delegate.deductSeatsIfScheduled(10L, 2)).thenReturn(Optional.of(new BigDecimal("150000.00")));

        var repo = new CachingTripRepository(delegate, cacheSupport, afterCommit, 60, 30);

        // Prime page 0, page 1, and detail cache independently
        PageResult<Trip> firstPage0 = repo.search(1L, 2L, date, page0);
        PageResult<Trip> secondPage0 = repo.search(1L, 2L, date, page0);
        PageResult<Trip> firstPage1 = repo.search(1L, 2L, date, page1);
        assertThat(repo.findById(10L)).isPresent();

        assertThat(secondPage0).usingRecursiveComparison().isEqualTo(page0Before);
        assertThat(firstPage0.hasNext()).isTrue();
        assertThat(firstPage1.hasPrevious()).isTrue();
        assertThat(firstPage1.items().getFirst().getId()).isEqualTo(11L);
        verify(delegate, times(1)).search(1L, 2L, date, page0);
        verify(delegate, times(1)).search(1L, 2L, date, page1);

        // Failed atomic deduction must NOT evict cache
        assertThat(repo.deductSeatsIfScheduled(10L, 99)).isEmpty();
        assertThat(repo.search(1L, 2L, date, page0).items().getFirst().getAvailableSeats()).isEqualTo(20);
        verify(delegate, times(1)).search(1L, 2L, date, page0);

        // Successful deduction inside a transaction evicts ONLY after commit
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        assertThat(repo.deductSeatsIfScheduled(10L, 2)).contains(new BigDecimal("150000.00"));

        assertThat(repo.findById(10L).orElseThrow().getAvailableSeats()).isEqualTo(20);
        assertThat(repo.search(1L, 2L, date, page0).items().getFirst().getAvailableSeats()).isEqualTo(20);
        verify(delegate, times(1)).findById(10L);
        verify(delegate, times(1)).search(1L, 2L, date, page0);

        // Commit transaction -> evicts detail key and bumps search version
        TransactionSynchronizationManager.getSynchronizations()
                .forEach(TransactionSynchronization::afterCommit);
        TransactionSynchronizationManager.clearSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(false);

        assertThat(repo.findById(10L).orElseThrow().getAvailableSeats()).isEqualTo(18);
        assertThat(repo.search(1L, 2L, date, page0).items().getFirst().getAvailableSeats()).isEqualTo(18);
        verify(delegate, times(2)).findById(10L);
        verify(delegate, times(2)).search(1L, 2L, date, page0);
    }
}