package com.example.busbooking.cache;

import com.example.busbooking.business.port.repository.TripRepository;
import com.example.busbooking.domain.enums.TripStatus;
import com.example.busbooking.domain.model.RouteSummary;
import com.example.busbooking.domain.model.Trip;
import com.example.busbooking.domain.model.VehicleSummary;
import com.example.busbooking.security.ratelimit.AuthRateLimitProperties;
import com.example.busbooking.security.ratelimit.RedisAuthRequestRateLimiter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RedisLiveIntegrationIT {

    private static LettuceConnectionFactory connectionFactory;
    private static StringRedisTemplate redis;
    private static boolean redisReachable;

    @BeforeAll
    static void connectRedis() {
        String host = System.getenv().getOrDefault("REDIS_HOST", "localhost");
        int port = Integer.parseInt(System.getenv().getOrDefault("REDIS_PORT", "6379"));
        connectionFactory = new LettuceConnectionFactory(new RedisStandaloneConfiguration(host, port));
        connectionFactory.afterPropertiesSet();
        redis = new StringRedisTemplate(connectionFactory);
        redis.afterPropertiesSet();
        try {
            String pong = connectionFactory.getConnection().ping();
            redisReachable = "PONG".equalsIgnoreCase(pong);
        } catch (RuntimeException ex) {
            redisReachable = false;
        }
    }

    @AfterAll
    static void closeRedis() {
        if (connectionFactory != null) {
            connectionFactory.destroy();
        }
    }

    @Test
    void sharedRateLimiterCoordinatesAcrossTwoIndependentInstances() {
        Assumptions.assumeTrue(redisReachable, "Local Redis is not reachable; skipping live Redis test");

        AuthRateLimitProperties properties = new AuthRateLimitProperties();
        properties.setWindowSeconds(30);
        properties.setLoginLimit(3);

        // Two separate limiter instances simulating two scaled backend containers
        var instanceA = new RedisAuthRequestRateLimiter(properties, Clock.systemUTC(), redis, new SimpleMeterRegistry());
        var instanceB = new RedisAuthRequestRateLimiter(properties, Clock.systemUTC(), redis, new SimpleMeterRegistry());

        String clientIp = "198.51.100." + UUID.randomUUID();
        String redisKey = "busbooking:rl:/api/auth/login:" + clientIp;
        try {
            assertThat(instanceA.consume(clientIp, "/api/auth/login").allowed()).isTrue(); // 1/3
            assertThat(instanceB.consume(clientIp, "/api/auth/login").allowed()).isTrue(); // 2/3
            assertThat(instanceA.consume(clientIp, "/api/auth/login").allowed()).isTrue(); // 3/3

            var fourth = instanceB.consume(clientIp, "/api/auth/login"); // 4/3 -> blocked!
            assertThat(fourth.allowed()).isFalse();
            assertThat(fourth.retryAfterSeconds()).isBetween(1L, 30L);
        } finally {
            redis.delete(redisKey);
        }
    }

    @Test
    void tripCacheRoundTripsThroughRealRedisAndInvalidates() {
        Assumptions.assumeTrue(redisReachable, "Local Redis is not reachable; skipping live Redis test");

        long testTripId = 9_999_001L;
        TripRepository delegate = mock(TripRepository.class);
        Trip initial = new Trip(testTripId, 1L, 2L,
                LocalDateTime.of(2026, 12, 20, 7, 30),
                LocalDateTime.of(2026, 12, 20, 10, 0),
                new BigDecimal("220000.50"), 15, TripStatus.SCHEDULED,
                new RouteSummary("Ha Noi", "Thanh Hoa", 150),
                new VehicleSummary("LIMOUSINE", 16, "Hoang Long"));
        Trip updated = new Trip(testTripId, 1L, 2L,
                initial.getDepartureTime(), initial.getArrivalTime(),
                initial.getPrice(), 14, TripStatus.SCHEDULED,
                initial.getRoute(), initial.getVehicle());

        when(delegate.findById(testTripId)).thenReturn(Optional.of(initial), Optional.of(updated));
        when(delegate.updateAvailableSeats(testTripId, -1)).thenReturn(true);

        var support = new RedisCacheSupport(redis, JsonMapper.builder().build(), new SimpleMeterRegistry(), 0);
        var repo = new CachingTripRepository(delegate, support, new AfterCommitExecutor(), 30, 15);

        String ver = support.getVersion(CacheKeys.TRIP_CATALOG_VERSION);
        String key = CacheKeys.tripDetail(ver, testTripId);
        try {
            redis.delete(key);

            // Miss -> populate real Redis
            Trip first = repo.findById(testTripId).orElseThrow();
            assertThat(first.getAvailableSeats()).isEqualTo(15);

            // Hit -> served from real Redis with exact BigDecimal & LocalDateTime
            Trip second = repo.findById(testTripId).orElseThrow();
            assertThat(second.getPrice()).isEqualByComparingTo("220000.50");
            assertThat(second.getDepartureTime()).isEqualTo(initial.getDepartureTime());
            verify(delegate, times(1)).findById(testTripId);

            // Seat update -> evicts key in real Redis
            repo.updateAvailableSeats(testTripId, -1);
            assertThat(redis.hasKey(key)).isFalse();

            // Next read fetches fresh seat count
            assertThat(repo.findById(testTripId).orElseThrow().getAvailableSeats()).isEqualTo(14);
            verify(delegate, times(2)).findById(testTripId);
        } finally {
            redis.delete(key);
        }
    }
}