package com.example.busbooking.phase2;

import com.example.busbooking.business.port.notification.EmailVerificationSender;
import com.example.busbooking.business.port.resilience.BulkheadExecutor;
import com.example.busbooking.config.ResilienceBulkheadExecutor;
import com.example.busbooking.config.ResilienceConfig;
import com.example.busbooking.config.ResilienceProperties;
import com.example.busbooking.domain.exception.BusinessException;
import com.example.busbooking.domain.exception.EmailDeliveryException;
import com.example.busbooking.domain.exception.ServiceBusyException;
import com.example.busbooking.exception.ApiErrorWriter;
import com.example.busbooking.exception.ErrorResponse;
import com.example.busbooking.exception.GlobalExceptionHandler;
import com.example.busbooking.notification.ResilientEmailVerificationSender;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.retry.RetryRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.ServletWebRequest;

import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ResiliencePatternsTest {

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> providerOf(T instance) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(instance);
        return provider;
    }

    @Test
    void bulkheadExecutor_shedsOverflowWithServiceBusyAnd503RetryAfter() throws Exception {
        ResilienceProperties props = new ResilienceProperties();
        props.setBookingWrite(new ResilienceProperties.BulkheadSpec(1, 0));
        ResilienceConfig cfg = new ResilienceConfig();
        BulkheadRegistry registry = cfg.bulkheadRegistry(props, ResiliencePatternsTest.<MeterRegistry>providerOf(new SimpleMeterRegistry()));
        BulkheadExecutor executor = new ResilienceBulkheadExecutor(registry);

        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<String> held = pool.submit(() -> executor.execute(BulkheadExecutor.BOOKING_WRITE, () -> {
                entered.countDown();
                try {
                    assertTrue(release.await(3, TimeUnit.SECONDS));
                } catch (InterruptedException ignored) {
                }
                return "ok";
            }));

            assertTrue(entered.await(2, TimeUnit.SECONDS));
            ServiceBusyException busy = assertThrows(ServiceBusyException.class,
                    () -> executor.execute(BulkheadExecutor.BOOKING_WRITE, () -> "rejected"));
            assertEquals(2L, busy.retryAfterSeconds());

            release.countDown();
            assertEquals("ok", held.get(3, TimeUnit.SECONDS));

            GlobalExceptionHandler handler = new GlobalExceptionHandler(
                    new ApiErrorWriter(new tools.jackson.databind.ObjectMapper(), Clock.systemUTC()));
            var resp = handler.serviceBusy(busy, new ServletWebRequest(new MockHttpServletRequest("POST", "/api/bookings")));
            assertEquals(503, resp.getStatusCode().value());
            assertEquals("2", resp.getHeaders().getFirst("Retry-After"));
            assertEquals("SERVICE_BUSY", ((ErrorResponse) resp.getBody()).error());
        }
    }

    @Test
    void resilientEmailSender_retriesTransientFailuresThenOpensCircuitBreaker() {
        ResilienceProperties props = new ResilienceProperties();
        props.getSmtpRetry().setMaxAttempts(3);
        props.getSmtpRetry().setWaitDurationMs(10);
        props.getSmtpCircuitBreaker().setMinimumNumberOfCalls(4);
        props.getSmtpCircuitBreaker().setSlidingWindowSize(4);
        props.getSmtpCircuitBreaker().setFailureRateThreshold(50.0f);

        ResilienceConfig cfg = new ResilienceConfig();
        ObjectProvider<MeterRegistry> meters = ResiliencePatternsTest.<MeterRegistry>providerOf(new SimpleMeterRegistry());
        BulkheadRegistry bh = cfg.bulkheadRegistry(props, meters);
        RetryRegistry retry = cfg.retryRegistry(props, meters);
        CircuitBreakerRegistry cb = cfg.circuitBreakerRegistry(props, meters);

        AtomicInteger calls = new AtomicInteger();
        EmailVerificationSender flaky = (email, code, exp) -> {
            if (calls.incrementAndGet() < 3) {
                throw new EmailDeliveryException();
            }
        };
        ResilientEmailVerificationSender sender = new ResilientEmailVerificationSender(flaky, bh, cb, retry);
        sender.send("alice@example.com", "123456", Instant.now().plusSeconds(300));
        assertEquals(3, calls.get());

        // BusinessException should be ignored by retry & CB
        EmailVerificationSender businessFail = (email, code, exp) -> {
            throw new BusinessException("bad input");
        };
        ResilientEmailVerificationSender bizSender = new ResilientEmailVerificationSender(businessFail, bh, cb, retry);
        assertThrows(BusinessException.class, () -> bizSender.send("bob@example.com", "123456", Instant.now()));
        assertEquals(CircuitBreaker.State.CLOSED, cb.circuitBreaker(BulkheadExecutor.SMTP).getState());

        // Continuous EmailDeliveryException should trip CircuitBreaker to OPEN
        AtomicInteger brokenCalls = new AtomicInteger();
        EmailVerificationSender alwaysBroken = (email, code, exp) -> {
            brokenCalls.incrementAndGet();
            throw new EmailDeliveryException();
        };
        ResilientEmailVerificationSender brokenSender = new ResilientEmailVerificationSender(alwaysBroken, bh, cb, retry);
        for (int i = 0; i < 3; i++) {
            assertThrows(EmailDeliveryException.class,
                    () -> brokenSender.send("charlie@example.com", "654321", Instant.now()));
        }
        assertEquals(CircuitBreaker.State.OPEN, cb.circuitBreaker(BulkheadExecutor.SMTP).getState());

        int callsBeforeShortCircuit = brokenCalls.get();
        assertThrows(EmailDeliveryException.class,
                () -> brokenSender.send("charlie@example.com", "654321", Instant.now()));
        assertEquals(callsBeforeShortCircuit, brokenCalls.get(),
                "Open circuit breaker must short-circuit without calling SMTP delegate");
    }
}
