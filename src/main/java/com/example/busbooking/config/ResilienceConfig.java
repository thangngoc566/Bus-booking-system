package com.example.busbooking.config;

import com.example.busbooking.business.port.resilience.BulkheadExecutor;
import com.example.busbooking.domain.exception.BusinessException;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.micrometer.tagged.TaggedBulkheadMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedCircuitBreakerMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedRetryMetrics;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

@Configuration
@EnableConfigurationProperties(ResilienceProperties.class)
public class ResilienceConfig {

    @Bean
    public BulkheadRegistry bulkheadRegistry(ResilienceProperties properties,
                                             ObjectProvider<MeterRegistry> meterProvider) {
        BulkheadRegistry registry = BulkheadRegistry.ofDefaults();
        registry.bulkhead(BulkheadExecutor.BOOKING_WRITE, bulkheadConfig(properties.getBookingWrite()));
        registry.bulkhead(BulkheadExecutor.TRIP_READ, bulkheadConfig(properties.getTripRead()));
        registry.bulkhead(BulkheadExecutor.SMTP, bulkheadConfig(properties.getSmtp()));
        MeterRegistry meters = meterProvider.getIfAvailable();
        if (meters != null) {
            TaggedBulkheadMetrics.ofBulkheadRegistry(registry).bindTo(meters);
        }
        return registry;
    }

    @Bean
    public RetryRegistry retryRegistry(ResilienceProperties properties,
                                       ObjectProvider<MeterRegistry> meterProvider) {
        ResilienceProperties.RetrySpec spec = properties.getSmtpRetry();
        RetryConfig smtpRetry = RetryConfig.custom()
                .maxAttempts(Math.max(1, spec.getMaxAttempts()))
                .intervalFunction(IntervalFunction.ofExponentialBackoff(
                        Math.max(10L, spec.getWaitDurationMs()),
                        Math.max(1.0, spec.getMultiplier())))
                .ignoreExceptions(BusinessException.class, CallNotPermittedException.class)
                .build();
        RetryRegistry registry = RetryRegistry.of(smtpRetry);
        registry.retry(BulkheadExecutor.SMTP, smtpRetry);
        MeterRegistry meters = meterProvider.getIfAvailable();
        if (meters != null) {
            TaggedRetryMetrics.ofRetryRegistry(registry).bindTo(meters);
        }
        return registry;
    }

    @Bean
    public CircuitBreakerRegistry circuitBreakerRegistry(ResilienceProperties properties,
                                                         ObjectProvider<MeterRegistry> meterProvider) {
        ResilienceProperties.CircuitBreakerSpec spec = properties.getSmtpCircuitBreaker();
        CircuitBreakerConfig smtpCb = CircuitBreakerConfig.custom()
                .failureRateThreshold(spec.getFailureRateThreshold())
                .minimumNumberOfCalls(Math.max(1, spec.getMinimumNumberOfCalls()))
                .slidingWindowSize(Math.max(1, spec.getSlidingWindowSize()))
                .waitDurationInOpenState(Duration.ofSeconds(Math.max(1L, spec.getWaitDurationInOpenStateSeconds())))
                .permittedNumberOfCallsInHalfOpenState(Math.max(1, spec.getPermittedNumberOfCallsInHalfOpenState()))
                .slowCallDurationThreshold(Duration.ofMillis(Math.max(50L, spec.getSlowCallDurationThresholdMs())))
                .slowCallRateThreshold(spec.getSlowCallRateThreshold())
                .ignoreExceptions(BusinessException.class)
                .build();
        CircuitBreakerRegistry registry = CircuitBreakerRegistry.of(smtpCb);
        registry.circuitBreaker(BulkheadExecutor.SMTP, smtpCb);
        MeterRegistry meters = meterProvider.getIfAvailable();
        if (meters != null) {
            TaggedCircuitBreakerMetrics.ofCircuitBreakerRegistry(registry).bindTo(meters);
        }
        return registry;
    }

    @Bean
    public BulkheadExecutor bulkheadExecutor(ResilienceProperties properties, BulkheadRegistry registry) {
        if (!properties.isEnabled()) {
            return BulkheadExecutor.noOp();
        }
        return new ResilienceBulkheadExecutor(registry);
    }

    private static BulkheadConfig bulkheadConfig(ResilienceProperties.BulkheadSpec spec) {
        return BulkheadConfig.custom()
                .maxConcurrentCalls(Math.max(1, spec.getMaxConcurrentCalls()))
                .maxWaitDuration(Duration.ofMillis(Math.max(0L, spec.getMaxWaitDurationMs())))
                .build();
    }
}
