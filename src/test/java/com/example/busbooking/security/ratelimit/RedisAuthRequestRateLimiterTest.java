package com.example.busbooking.security.ratelimit;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Clock;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RedisAuthRequestRateLimiterTest {

    private StringRedisTemplate redis;
    private SimpleMeterRegistry meters;
    private AuthRateLimitProperties properties;

    @BeforeEach
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        meters = new SimpleMeterRegistry();
        properties = new AuthRateLimitProperties();
        properties.setWindowSeconds(60);
        properties.setLoginLimit(2);
    }

    @Test
    @SuppressWarnings("unchecked")
    void enforcesQuotaAndReturnsRetryAfter() {
        when(redis.execute(any(RedisScript.class), anyList(), anyString()))
                .thenReturn(List.of(1L, 60L))
                .thenReturn(List.of(2L, 58L))
                .thenReturn(List.of(3L, 55L));

        var limiter = new RedisAuthRequestRateLimiter(properties, Clock.systemUTC(), redis, meters);

        assertThat(limiter.consume("127.0.0.1", "/api/auth/login").allowed()).isTrue();
        assertThat(limiter.consume("127.0.0.1", "/api/auth/login").allowed()).isTrue();

        var blocked = limiter.consume("127.0.0.1", "/api/auth/login");
        assertThat(blocked.allowed()).isFalse();
        assertThat(blocked.retryAfterSeconds()).isEqualTo(55L);
        assertThat(meters.counter("busbooking.ratelimit.requests",
                "endpoint", "/api/auth/login", "result", "blocked").count()).isEqualTo(1.0);
    }

    @Test
    @SuppressWarnings("unchecked")
    void bookingLimitIsDisabledWhenZeroAndActiveWhenPositive() {
        properties.setBookingLimit(0);
        var disabledLimiter = new RedisAuthRequestRateLimiter(properties, Clock.systemUTC(), redis, meters);
        assertThat(disabledLimiter.consume("127.0.0.1", "/api/bookings").allowed()).isTrue();
        verify(redis, never()).execute(any(RedisScript.class), anyList(), anyString());

        properties.setBookingLimit(1);
        when(redis.execute(any(RedisScript.class), anyList(), anyString()))
                .thenReturn(List.of(1L, 60L))
                .thenReturn(List.of(2L, 42L));

        var enabledLimiter = new RedisAuthRequestRateLimiter(properties, Clock.systemUTC(), redis, meters);
        assertThat(enabledLimiter.consume("127.0.0.1", "/api/bookings").allowed()).isTrue();
        var blocked = enabledLimiter.consume("127.0.0.1", "/api/bookings");
        assertThat(blocked.allowed()).isFalse();
        assertThat(blocked.retryAfterSeconds()).isEqualTo(42L);
    }

    @Test
    @SuppressWarnings("unchecked")
    void failsOpenWhenConfiguredAndRedisThrows() {
        properties.setRedisFailOpen(true);
        when(redis.execute(any(RedisScript.class), anyList(), anyString()))
                .thenThrow(new RedisConnectionFailureException("Connection refused"));

        var limiter = new RedisAuthRequestRateLimiter(properties, Clock.systemUTC(), redis, meters);
        var decision = limiter.consume("127.0.0.1", "/api/auth/login");

        assertThat(decision.allowed()).isTrue();
        assertThat(meters.counter("busbooking.ratelimit.requests",
                "endpoint", "/api/auth/login", "result", "fallback_allow").count()).isEqualTo(1.0);
    }

    @Test
    @SuppressWarnings("unchecked")
    void failsClosedWhenConfiguredAndRedisThrows() {
        properties.setRedisFailOpen(false);
        when(redis.execute(any(RedisScript.class), anyList(), anyString()))
                .thenThrow(new RedisConnectionFailureException("Connection refused"));

        var limiter = new RedisAuthRequestRateLimiter(properties, Clock.systemUTC(), redis, meters);
        var decision = limiter.consume("127.0.0.1", "/api/auth/login");

        assertThat(decision.allowed()).isFalse();
        assertThat(decision.retryAfterSeconds()).isEqualTo(60L);
        assertThat(meters.counter("busbooking.ratelimit.requests",
                "endpoint", "/api/auth/login", "result", "fallback_deny").count()).isEqualTo(1.0);
    }
}