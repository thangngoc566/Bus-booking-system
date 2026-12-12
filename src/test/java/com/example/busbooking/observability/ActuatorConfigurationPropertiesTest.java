package com.example.busbooking.observability;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class ActuatorConfigurationPropertiesTest {

    @Test
    void applicationPropertiesEnforceLeastPrivilegeActuatorAndSeparatedProbes() throws IOException {
        Properties properties = loadApplicationProperties();

        String exposureDefault = defaultValue(properties, "management.endpoints.web.exposure.include");
        Set<String> exposed = splitCsv(exposureDefault);
        assertThat(exposed).containsExactlyInAnyOrder("health", "info", "metrics", "prometheus");
        assertThat(exposed).doesNotContain("*", "env", "beans", "heapdump", "shutdown");

        assertThat(properties.getProperty("management.endpoint.health.probes.enabled")).isEqualTo("true");
        assertThat(properties.getProperty("management.endpoint.health.show-details")).isEqualTo("when-authorized");
        assertThat(properties.getProperty("management.endpoint.health.show-components")).isEqualTo("when-authorized");

        Set<String> healthRoles = splitCsv(properties.getProperty("management.endpoint.health.roles"));
        assertThat(healthRoles).contains("ADMIN", "SUPER_ADMIN");

        Set<String> livenessInclude = splitCsv(properties.getProperty("management.endpoint.health.group.liveness.include"));
        assertThat(livenessInclude).containsExactly("livenessState").doesNotContain("db");

        Set<String> readinessInclude = splitCsv(properties.getProperty("management.endpoint.health.group.readiness.include"));
        assertThat(readinessInclude).contains("readinessState", "db");

        assertThat(properties.getProperty("management.info.env.enabled")).isEqualTo("false");
        assertThat(properties.getProperty("management.metrics.distribution.percentiles-histogram.http.server.requests"))
                .isEqualTo("true");
    }

    private static Properties loadApplicationProperties() throws IOException {
        var properties = new Properties();
        try (InputStream stream = new ClassPathResource("application.properties").getInputStream()) {
            properties.load(stream);
        }
        return properties;
    }

    private static String defaultValue(Properties properties, String key) {
        String raw = properties.getProperty(key);
        assertThat(raw).as("Property %s must be configured", key).isNotNull();
        if (raw.startsWith("${") && raw.endsWith("}")) {
            int colonIndex = raw.indexOf(':');
            if (colonIndex > 0) {
                return raw.substring(colonIndex + 1, raw.length() - 1);
            }
        }
        return raw;
    }

    private static Set<String> splitCsv(String raw) {
        assertThat(raw).isNotBlank();
        return Arrays.stream(raw.split(","))
                .map(String::strip)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toSet());
    }
}
