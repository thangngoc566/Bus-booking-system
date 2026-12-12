package com.example.busbooking.observability;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.config.MeterFilter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.micrometer.metrics.autoconfigure.MeterRegistryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Configures Micrometer common tags and metric cardinality safeguards for Prometheus scraping.
 */
@Configuration
public class ObservabilityMetricsConfig {
    public static final String HTTP_SERVER_REQUESTS_METRIC = "http.server.requests";
    public static final int MAX_HTTP_URI_TAGS = 100;

    /**
     * Attaches the application name tag to every exported metric so dashboards and Prometheus
     * scrapes can filter by service consistently.
     */
    @Bean
    public MeterRegistryCustomizer<MeterRegistry> observabilityCommonTags(
            @Value("${spring.application.name:busbooking}") String applicationName) {
        return registry -> registry.config().commonTags("application", applicationName);
    }

    /**
     * Caps distinct {@code uri} tag values on HTTP server request timers to prevent unbounded
     * metric cardinality from arbitrary probed or 404 URLs.
     */
    @Bean
    public MeterFilter httpUriCardinalityGuard() {
        return MeterFilter.maximumAllowableTags(
                HTTP_SERVER_REQUESTS_METRIC,
                "uri",
                MAX_HTTP_URI_TAGS,
                MeterFilter.deny());
    }
}
