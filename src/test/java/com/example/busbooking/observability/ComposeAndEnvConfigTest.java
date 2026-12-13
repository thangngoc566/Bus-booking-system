package com.example.busbooking.observability;

import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ComposeAndEnvConfigTest {

    @Test
    @SuppressWarnings("unchecked")
    void composeYamlConfiguresBackendReadinessHealthcheckAndHealthyDependencies() throws IOException {
        String rawCompose = Files.readString(Path.of("compose.yaml"));
        assertThat(rawCompose).contains("# --- PHASE 2: C ---");

        Map<String, Object> root = new Yaml().load(rawCompose);
        Map<String, Object> services = (Map<String, Object>) root.get("services");
        assertThat(services).containsKeys("postgres", "backend", "mailpit");

        Map<String, Object> postgres = (Map<String, Object>) services.get("postgres");
        assertThat(postgres).containsKey("healthcheck");

        Map<String, Object> backend = (Map<String, Object>) services.get("backend");
        Map<String, Object> dependsOn = (Map<String, Object>) backend.get("depends_on");
        Map<String, Object> postgresDep = (Map<String, Object>) dependsOn.get("postgres");
        assertThat(postgresDep).containsEntry("condition", "service_healthy");

        Map<String, Object> backendEnv = (Map<String, Object>) backend.get("environment");
        assertThat(backendEnv)
                .containsKeys("ACTUATOR_ENDPOINTS", "OBS_ACCESS_LOG_ENABLED", "OBS_SLOW_REQUEST_MS");

        Map<String, Object> healthcheck = (Map<String, Object>) backend.get("healthcheck");
        assertThat(healthcheck)
                .isNotNull()
                .containsKeys("test", "interval", "timeout", "retries", "start_period");

        List<String> testCmd = (List<String>) healthcheck.get("test");
        assertThat(String.join(" ", testCmd))
                .contains("http://localhost:8085/actuator/health/readiness");
    }

    @Test
    void envExampleFilesDeclarePhase2CObservabilityDefaults() throws IOException {
        for (String fileName : List.of(".env.example", ".env.docker.example")) {
            String content = Files.readString(Path.of(fileName));
            assertThat(content)
                    .as("Expected Phase 2 C defaults in %s", fileName)
                    .contains("# --- PHASE 2: C ---")
                    .contains("ACTUATOR_ENDPOINTS=health,info,metrics,prometheus")
                    .contains("OBS_ACCESS_LOG_ENABLED=true")
                    .contains("OBS_SLOW_REQUEST_MS=500");
        }
    }
}
