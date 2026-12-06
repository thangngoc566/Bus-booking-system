package com.example.busbooking.notification;

import com.example.busbooking.business.port.notification.EmailVerificationSender;
import com.example.busbooking.business.port.resilience.BulkheadExecutor;
import com.example.busbooking.domain.exception.BusinessException;
import com.example.busbooking.domain.exception.EmailDeliveryException;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.function.Supplier;

public class ResilientEmailVerificationSender implements EmailVerificationSender {
    private static final Logger log = LoggerFactory.getLogger(ResilientEmailVerificationSender.class);

    private final EmailVerificationSender delegate;
    private final Bulkhead bulkhead;
    private final CircuitBreaker circuitBreaker;
    private final Retry retry;

    public ResilientEmailVerificationSender(EmailVerificationSender delegate,
                                            BulkheadRegistry bulkheadRegistry,
                                            CircuitBreakerRegistry circuitBreakerRegistry,
                                            RetryRegistry retryRegistry) {
        this.delegate = delegate;
        this.bulkhead = bulkheadRegistry.bulkhead(BulkheadExecutor.SMTP);
        this.circuitBreaker = circuitBreakerRegistry.circuitBreaker(BulkheadExecutor.SMTP);
        this.retry = retryRegistry.retry(BulkheadExecutor.SMTP);
    }

    @Override
    public void send(String email, String code, Instant expiresAt) {
        Supplier<Void> guarded = () -> {
            delegate.send(email, code, expiresAt);
            return null;
        };
        Supplier<Void> withBulkhead = Bulkhead.decorateSupplier(bulkhead, guarded);
        Supplier<Void> withCircuitBreaker = CircuitBreaker.decorateSupplier(circuitBreaker, withBulkhead);
        Supplier<Void> withRetry = Retry.decorateSupplier(retry, withCircuitBreaker);
        try {
            withRetry.get();
        } catch (BusinessException | EmailDeliveryException ex) {
            throw ex;
        } catch (CallNotPermittedException ex) {
            log.warn("SMTP circuit breaker is OPEN for recipient={}: {}", maskEmail(email), ex.getMessage());
            throw new EmailDeliveryException();
        } catch (BulkheadFullException ex) {
            log.warn("SMTP bulkhead is full for recipient={}: {}", maskEmail(email), ex.getMessage());
            throw new EmailDeliveryException();
        } catch (RuntimeException ex) {
            log.warn("Resilient SMTP delivery failed for recipient={}: {}", maskEmail(email), ex.getClass().getSimpleName());
            throw new EmailDeliveryException();
        }
    }

    public static String maskEmail(String email) {
        if (email == null || email.isBlank()) {
            return "***";
        }
        int at = email.indexOf('@');
        if (at <= 1) {
            return "***" + (at >= 0 ? email.substring(at) : "");
        }
        return email.charAt(0) + "***" + email.substring(at);
    }
}
