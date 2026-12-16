package com.example.busbooking.security;

import com.example.busbooking.exception.ApiErrorWriter;
import com.example.busbooking.security.ratelimit.AuthRateLimitFilter;
import com.example.busbooking.security.ratelimit.AuthRateLimitProperties;
import com.example.busbooking.security.ratelimit.AuthRequestRateLimiter;
import com.example.busbooking.security.ratelimit.RedisAuthRequestRateLimiter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RateLimitSecurityHardeningTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void allProtectedEndpointsEnforceExactQuotaAndReturnJson429WithRetryAfter() throws Exception {
        AuthRateLimitProperties properties = baseProperties();
        properties.setRegisterLimit(2);
        properties.setLoginLimit(2);
        properties.setVerifyLimit(2);
        properties.setResendLimit(2);
        properties.setBookingLimit(2);
        properties.setWindowSeconds(60);

        AuthRateLimitFilter filter = new AuthRateLimitFilter(
                new AuthRequestRateLimiter(properties, fixedClock()),
                new ApiErrorWriter(JSON, fixedClock()));

        for (String path : List.of(
                "/api/auth/register",
                "/api/auth/login",
                "/api/auth/verify-email",
                "/api/auth/resend-verification",
                "/api/bookings")) {
            for (int attempt = 1; attempt <= 2; attempt++) {
                AtomicInteger passed = new AtomicInteger();
                MockHttpServletResponse response = invoke(filter, "POST", path, "198.51.100.10", MapHeaders.empty(), passed);
                assertThat(response.getStatus()).isEqualTo(200);
                assertThat(passed.get()).isEqualTo(1);
            }

            AtomicInteger blockedPass = new AtomicInteger();
            MockHttpServletResponse blocked = invoke(filter, "POST", path, "198.51.100.10", MapHeaders.empty(), blockedPass);
            assertThat(blocked.getStatus()).isEqualTo(429);
            assertThat(blockedPass.get()).isZero();
            assertThat(Integer.parseInt(blocked.getHeader(HttpHeaders.RETRY_AFTER))).isBetween(1, 60);
            assertThat(JSON.readTree(blocked.getContentAsByteArray()).get("error").asString()).isEqualTo("RATE_LIMITED");
        }
    }

    @Test
    void spoofedProxyHeadersDoNotBypassQuotaAndDifferentIpOrUnprotectedGetIsUnaffected() throws Exception {
        AuthRateLimitProperties properties = baseProperties();
        properties.setLoginLimit(1);
        AuthRateLimitFilter filter = new AuthRateLimitFilter(
                new AuthRequestRateLimiter(properties, fixedClock()),
                new ApiErrorWriter(JSON, fixedClock()));

        assertThat(invoke(filter, "POST", "/api/auth/login", "203.0.113.5",
                MapHeaders.of("X-Forwarded-For", "1.1.1.1", "Forwarded", "for=1.1.1.1"), new AtomicInteger()).getStatus())
                .isEqualTo(200);

        MockHttpServletResponse spoofedRetry = invoke(filter, "POST", "/api/auth/login", "203.0.113.5",
                MapHeaders.of("X-Forwarded-For", "9.9.9.9", "Forwarded", "for=8.8.8.8"), new AtomicInteger());
        assertThat(spoofedRetry.getStatus()).isEqualTo(429);

        // Distinct client IP and non-rate-limited GET route stay unblocked.
        assertThat(invoke(filter, "POST", "/api/auth/login", "203.0.113.6", MapHeaders.empty(), new AtomicInteger()).getStatus())
                .isEqualTo(200);
        assertThat(invoke(filter, "GET", "/api/trips", "203.0.113.5", MapHeaders.empty(), new AtomicInteger()).getStatus())
                .isEqualTo(200);
    }

    @Test
    void bookingLimitZeroDisablesRateLimitingAndWindowResetRestoresQuota() throws Exception {
        AuthRateLimitProperties disabledProps = baseProperties();
        disabledProps.setBookingLimit(0);
        AuthRateLimitFilter unlimitedFilter = new AuthRateLimitFilter(
                new AuthRequestRateLimiter(disabledProps, fixedClock()),
                new ApiErrorWriter(JSON, fixedClock()));

        for (int i = 0; i < 10; i++) {
            assertThat(invoke(unlimitedFilter, "POST", "/api/bookings", "198.51.100.77",
                    MapHeaders.empty(), new AtomicInteger()).getStatus()).isEqualTo(200);
        }

        MutableClock clock = new MutableClock(Instant.parse("2026-12-16T10:00:00Z"));
        AuthRateLimitProperties windowedProps = baseProperties();
        windowedProps.setWindowSeconds(30);
        windowedProps.setBookingLimit(1);
        AuthRateLimitFilter windowedFilter = new AuthRateLimitFilter(
                new AuthRequestRateLimiter(windowedProps, clock),
                new ApiErrorWriter(JSON, clock));

        assertThat(invoke(windowedFilter, "POST", "/api/bookings", "198.51.100.88",
                MapHeaders.empty(), new AtomicInteger()).getStatus()).isEqualTo(200);
        assertThat(invoke(windowedFilter, "POST", "/api/bookings", "198.51.100.88",
                MapHeaders.empty(), new AtomicInteger()).getStatus()).isEqualTo(429);

        clock.advanceSeconds(31);
        assertThat(invoke(windowedFilter, "POST", "/api/bookings", "198.51.100.88",
                MapHeaders.empty(), new AtomicInteger()).getStatus()).isEqualTo(200);
    }

    @Test
    @SuppressWarnings("unchecked")
    void redisOutageHonorsFailOpenAndFailClosedThroughHttpFilter() throws Exception {
        StringRedisTemplate brokenRedis = mock(StringRedisTemplate.class);
        when(brokenRedis.execute(any(RedisScript.class), anyList(), any()))
                .thenThrow(new IllegalStateException("Redis connection refused"));

        AuthRateLimitProperties failOpenProps = baseProperties();
        failOpenProps.setBookingLimit(3);
        failOpenProps.setRedisFailOpen(true);
        SimpleMeterRegistry openMeters = new SimpleMeterRegistry();
        AuthRateLimitFilter failOpenFilter = new AuthRateLimitFilter(
                new RedisAuthRequestRateLimiter(failOpenProps, fixedClock(), brokenRedis, openMeters),
                new ApiErrorWriter(JSON, fixedClock()));

        AtomicInteger openPassed = new AtomicInteger();
        MockHttpServletResponse openResponse = invoke(
                failOpenFilter, "POST", "/api/bookings", "198.51.100.90", MapHeaders.empty(), openPassed);
        assertThat(openResponse.getStatus()).isEqualTo(200);
        assertThat(openPassed.get()).isEqualTo(1);
        assertThat(openMeters.get("busbooking.ratelimit.requests")
                .tag("endpoint", "/api/bookings")
                .tag("result", "fallback_allow")
                .counter().count()).isEqualTo(1.0);

        AuthRateLimitProperties failClosedProps = baseProperties();
        failClosedProps.setWindowSeconds(45);
        failClosedProps.setBookingLimit(3);
        failClosedProps.setRedisFailOpen(false);
        SimpleMeterRegistry closedMeters = new SimpleMeterRegistry();
        AuthRateLimitFilter failClosedFilter = new AuthRateLimitFilter(
                new RedisAuthRequestRateLimiter(failClosedProps, fixedClock(), brokenRedis, closedMeters),
                new ApiErrorWriter(JSON, fixedClock()));

        AtomicInteger closedPassed = new AtomicInteger();
        MockHttpServletResponse closedResponse = invoke(
                failClosedFilter, "POST", "/api/bookings", "198.51.100.91", MapHeaders.empty(), closedPassed);
        assertThat(closedResponse.getStatus()).isEqualTo(429);
        assertThat(closedPassed.get()).isZero();
        assertThat(closedResponse.getHeader(HttpHeaders.RETRY_AFTER)).isEqualTo("45");
        assertThat(JSON.readTree(closedResponse.getContentAsByteArray()).get("error").asString()).isEqualTo("RATE_LIMITED");
        assertThat(closedMeters.get("busbooking.ratelimit.requests")
                .tag("endpoint", "/api/bookings")
                .tag("result", "fallback_deny")
                .counter().count()).isEqualTo(1.0);
    }

    private static MockHttpServletResponse invoke(
            AuthRateLimitFilter filter,
            String method,
            String path,
            String remoteAddr,
            List<String[]> headers,
            AtomicInteger chainCalls) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        request.setRemoteAddr(remoteAddr);
        for (String[] header : headers) {
            request.addHeader(header[0], header[1]);
        }
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain() {
            @Override
            public void doFilter(jakarta.servlet.ServletRequest req, jakarta.servlet.ServletResponse res) {
                chainCalls.incrementAndGet();
            }
        };
        filter.doFilter(request, response, chain);
        return response;
    }

    private static AuthRateLimitProperties baseProperties() {
        AuthRateLimitProperties properties = new AuthRateLimitProperties();
        properties.setWindowSeconds(60);
        properties.setMaxKeys(1000);
        properties.setRegisterLimit(5);
        properties.setLoginLimit(10);
        properties.setVerifyLimit(20);
        properties.setResendLimit(5);
        properties.setBookingLimit(0);
        return properties;
    }

    private static Clock fixedClock() {
        return Clock.fixed(Instant.parse("2026-12-16T10:00:00Z"), ZoneOffset.UTC);
    }

    private static final class MapHeaders {
        private static List<String[]> empty() {
            return List.of();
        }

        private static List<String[]> of(String k1, String v1, String k2, String v2) {
            return List.of(new String[]{k1, v1}, new String[]{k2, v2});
        }
    }

    private static final class MutableClock extends Clock {
        private Instant current;

        private MutableClock(Instant initial) {
            this.current = initial;
        }

        private void advanceSeconds(long seconds) {
            current = current.plusSeconds(seconds);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }
    }
}
