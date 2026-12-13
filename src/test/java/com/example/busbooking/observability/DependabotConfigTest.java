package com.example.busbooking.observability;

import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class DependabotConfigTest {

    @Test
    @SuppressWarnings("unchecked")
    void dependabotCoversMavenDockerAndGitHubActionsWithBoundedSchedule() throws IOException {
        String content = Files.readString(Path.of(".github/dependabot.yml"));
        Map<String, Object> root = new Yaml().load(content);

        assertThat(root).containsEntry("version", 2);

        List<Map<String, Object>> updates = (List<Map<String, Object>>) root.get("updates");
        assertThat(updates).hasSize(3);

        Map<String, Map<String, Object>> byEcosystem = updates.stream()
                .collect(Collectors.toMap(
                        entry -> (String) entry.get("package-ecosystem"),
                        Function.identity()));

        assertThat(byEcosystem).containsOnlyKeys("maven", "docker", "github-actions");

        for (Map<String, Object> entry : updates) {
            assertThat(entry).containsEntry("directory", "/");

            Map<String, Object> schedule = (Map<String, Object>) entry.get("schedule");
            assertThat(schedule)
                    .containsEntry("interval", "weekly")
                    .containsEntry("day", "monday")
                    .containsEntry("time", "09:00")
                    .containsEntry("timezone", "Asia/Ho_Chi_Minh");

            int prLimit = ((Number) entry.get("open-pull-requests-limit")).intValue();
            assertThat(prLimit).isBetween(1, 5);

            List<String> labels = (List<String>) entry.get("labels");
            assertThat(labels).contains("dependencies");

            Map<String, Object> commitMsg = (Map<String, Object>) entry.get("commit-message");
            assertThat((String) commitMsg.get("prefix")).startsWith("chore(");
        }

        Map<String, Object> mavenGroups = (Map<String, Object>) byEcosystem.get("maven").get("groups");
        Map<String, Object> minorAndPatch = (Map<String, Object>) mavenGroups.get("maven-minor-and-patch");
        List<String> updateTypes = (List<String>) minorAndPatch.get("update-types");
        assertThat(updateTypes).containsExactlyInAnyOrder("minor", "patch");
    }
}
