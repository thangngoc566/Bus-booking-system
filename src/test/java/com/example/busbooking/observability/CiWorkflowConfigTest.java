package com.example.busbooking.observability;

import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CiWorkflowConfigTest {

    @Test
    @SuppressWarnings("unchecked")
    void ciWorkflowConfiguresPostgresRedisTestsAndDockerBuildVerification() throws IOException {
        String content = Files.readString(Path.of(".github/workflows/ci.yml"));
        Map<String, Object> root = new Yaml().load(content);

        assertThat(root).containsEntry("name", "CI");

        Map<String, Object> triggers = (Map<String, Object>) (root.containsKey("on")
                ? root.get("on")
                : root.get(Boolean.TRUE));
        assertThat(triggers).containsKeys("push", "pull_request");

        Map<String, Object> push = (Map<String, Object>) triggers.get("push");
        List<String> pushBranches = (List<String>) push.get("branches");
        assertThat(pushBranches).contains("main", "feature/phase2-*");

        Map<String, Object> pullRequest = (Map<String, Object>) triggers.get("pull_request");
        List<String> prBranches = (List<String>) pullRequest.get("branches");
        assertThat(prBranches).contains("main");

        Map<String, Object> permissions = (Map<String, Object>) root.get("permissions");
        assertThat(permissions).containsEntry("contents", "read");

        Map<String, Object> concurrency = (Map<String, Object>) root.get("concurrency");
        assertThat(concurrency).containsEntry("cancel-in-progress", true);

        Map<String, Object> jobs = (Map<String, Object>) root.get("jobs");
        assertThat(jobs).containsOnlyKeys("test", "docker-build");

        Map<String, Object> testJob = (Map<String, Object>) jobs.get("test");
        assertThat(testJob).containsEntry("runs-on", "ubuntu-latest");

        Map<String, Object> services = (Map<String, Object>) testJob.get("services");
        assertThat(services).containsKeys("postgres", "redis");

        Map<String, Object> postgres = (Map<String, Object>) services.get("postgres");
        assertThat(postgres).containsEntry("image", "postgres:16");
        assertThat((List<String>) postgres.get("ports")).contains("55433:5432");
        assertThat((String) postgres.get("options")).contains("pg_isready");

        Map<String, Object> redis = (Map<String, Object>) services.get("redis");
        assertThat(redis).containsEntry("image", "redis:7-alpine");
        assertThat((List<String>) redis.get("ports")).contains("6379:6379");
        assertThat((String) redis.get("options")).contains("redis-cli ping");

        List<Map<String, Object>> testSteps = (List<Map<String, Object>>) testJob.get("steps");
        Map<String, Object> javaStep = testSteps.stream()
                .filter(step -> "actions/setup-java@v4".equals(step.get("uses")))
                .findFirst()
                .orElseThrow();
        Map<String, Object> javaWith = (Map<String, Object>) javaStep.get("with");
        assertThat(javaWith)
                .containsEntry("java-version", "21")
                .containsEntry("cache", "maven");

        Map<String, Object> mavenStep = testSteps.stream()
                .filter(step -> step.get("run") != null && step.get("run").toString().contains("./mvnw"))
                .findFirst()
                .orElseThrow();
        assertThat(mavenStep.get("run").toString())
                .contains("chmod +x mvnw")
                .contains("./mvnw -B test");

        Map<String, Object> dockerJob = (Map<String, Object>) jobs.get("docker-build");
        assertThat(dockerJob).containsEntry("needs", "test");

        List<Map<String, Object>> dockerSteps = (List<Map<String, Object>>) dockerJob.get("steps");
        Map<String, Object> buildStep = dockerSteps.stream()
                .filter(step -> "docker/build-push-action@v6".equals(step.get("uses")))
                .findFirst()
                .orElseThrow();
        Map<String, Object> buildWith = (Map<String, Object>) buildStep.get("with");
        assertThat(buildWith)
                .containsEntry("file", "./Dockerfile")
                .containsEntry("push", false);

        boolean validatesCompose = dockerSteps.stream()
                .anyMatch(step -> step.get("run") != null
                        && step.get("run").toString().contains("docker compose -f compose.yaml config --quiet"));
        assertThat(validatesCompose).isTrue();
    }
}
