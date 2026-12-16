package com.example.busbooking.data;

import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class DbTuningConfigTest {

    @Test
    void applicationPropertiesEnforcesOsivOffLockTimeoutAndHikariDefaults() throws Exception {
        String content = Files.readString(Path.of("src/main/resources/application.properties"));
        assertThat(content)
                .contains("spring.jpa.open-in-view=false")
                .contains("# --- PHASE 2: A ---")
                .contains("spring.datasource.hikari.maximum-pool-size=${DB_POOL_MAX_SIZE:12}")
                .contains("spring.datasource.hikari.minimum-idle=${DB_POOL_MIN_IDLE:4}")
                .contains("spring.datasource.hikari.connection-timeout=${DB_POOL_CONNECTION_TIMEOUT_MS:5000}")
                .contains("spring.datasource.hikari.data-source-properties.options=-c lock_timeout=${DB_LOCK_TIMEOUT_MS:3000}");
    }

    @Test
    @SuppressWarnings("unchecked")
    void composeAndEnvExamplesDeclarePhase2ADbPoolAndLockTimeoutDefaults() throws Exception {
        String rawCompose = Files.readString(Path.of("compose.yaml"));
        assertThat(rawCompose).contains("# --- PHASE 2: A ---");

        Map<String, Object> root = new Yaml().load(rawCompose);
        Map<String, Object> services = (Map<String, Object>) root.get("services");
        Map<String, Object> backend = (Map<String, Object>) services.get("backend");
        Map<String, Object> env = (Map<String, Object>) backend.get("environment");
        assertThat(env).containsKeys(
                "DB_POOL_MAX_SIZE",
                "DB_POOL_MIN_IDLE",
                "DB_POOL_CONNECTION_TIMEOUT_MS",
                "DB_LOCK_TIMEOUT_MS"
        );

        for (String fileName : List.of(".env.example", ".env.docker.example")) {
            String envContent = Files.readString(Path.of(fileName));
            assertThat(envContent)
                    .as("Expected Phase 2 A defaults in %s", fileName)
                    .contains("# --- PHASE 2: A ---")
                    .contains("DB_POOL_MAX_SIZE=12")
                    .contains("DB_POOL_MIN_IDLE=4")
                    .contains("DB_POOL_CONNECTION_TIMEOUT_MS=5000")
                    .contains("DB_LOCK_TIMEOUT_MS=3000");
        }
    }
}

