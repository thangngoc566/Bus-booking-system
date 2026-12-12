package com.example.busbooking.observability;

import jakarta.servlet.DispatcherType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

import java.util.EnumSet;

/**
 * Registers servlet correlation and access-logging filters ahead of Spring Security so even
 * early 401/403/429 responses receive an {@code X-Request-ID} header and correlated logs.
 */
@Configuration
public class ObservabilityWebConfig {

    @Bean
    public FilterRegistrationBean<RequestIdFilter> requestIdFilterRegistration() {
        var registration = new FilterRegistrationBean<>(new RequestIdFilter());
        registration.setName("requestIdFilter");
        registration.addUrlPatterns("/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        registration.setDispatcherTypes(EnumSet.of(
                DispatcherType.REQUEST,
                DispatcherType.ERROR,
                DispatcherType.ASYNC));
        return registration;
    }

    @Bean
    public FilterRegistrationBean<HttpAccessLogFilter> httpAccessLogFilterRegistration(
            @Value("${observability.logging.access-log-enabled:true}") boolean accessLogEnabled,
            @Value("${observability.logging.slow-request-threshold-ms:500}") long slowRequestThresholdMs) {
        var registration = new FilterRegistrationBean<>(
                new HttpAccessLogFilter(accessLogEnabled, slowRequestThresholdMs));
        registration.setName("httpAccessLogFilter");
        registration.addUrlPatterns("/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 1);
        registration.setDispatcherTypes(EnumSet.of(DispatcherType.REQUEST));
        return registration;
    }
}
