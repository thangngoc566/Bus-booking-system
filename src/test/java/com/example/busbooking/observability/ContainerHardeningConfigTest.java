package com.example.busbooking.observability;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class ContainerHardeningConfigTest {

    @Test
    void dockerfileEnforcesMultiStageLayerCachingNonRootJvmLimitsAndHealthcheck() throws IOException {
        String dockerfile = Files.readString(Path.of("Dockerfile"));

        int buildStageIndex = dockerfile.indexOf("FROM maven:3.9-eclipse-temurin-21 AS build");
        int runtimeStageIndex = dockerfile.indexOf("FROM eclipse-temurin:21-jre");
        int copyPomIndex = dockerfile.indexOf("COPY pom.xml .");
        int goOfflineIndex = dockerfile.indexOf("dependency:go-offline");
        int copySrcIndex = dockerfile.indexOf("COPY src ./src");
        int userAppUserIndex = dockerfile.indexOf("USER appuser");
        int entrypointIndex = dockerfile.indexOf("ENTRYPOINT [\"java\"");

        assertThat(buildStageIndex).isNotNegative();
        assertThat(runtimeStageIndex).isGreaterThan(buildStageIndex);
        assertThat(copyPomIndex).isGreaterThan(buildStageIndex);
        assertThat(goOfflineIndex).isGreaterThan(copyPomIndex);
        assertThat(copySrcIndex).isGreaterThan(goOfflineIndex);

        assertThat(dockerfile).contains("groupadd --system --gid 1001 appgroup");
        assertThat(dockerfile).contains("useradd --system --uid 1001 --gid appgroup");
        assertThat(dockerfile).contains("COPY --from=build --chown=appuser:appgroup /app/target/*.jar /app/app.jar");
        assertThat(userAppUserIndex).isGreaterThan(runtimeStageIndex);
        assertThat(entrypointIndex).isGreaterThan(userAppUserIndex);
        assertThat(dockerfile.substring(userAppUserIndex)).doesNotContain("USER root");

        assertThat(dockerfile)
                .contains("HEALTHCHECK ")
                .contains("http://localhost:8085/actuator/health/liveness");

        assertThat(dockerfile)
                .contains("-XX:+UseContainerSupport")
                .contains("-XX:MaxRAMPercentage=75.0")
                .contains("-XX:InitialRAMPercentage=50.0")
                .contains("-XX:+ExitOnOutOfMemoryError")
                .contains("\"/app/app.jar\"");
    }

    @Test
    void dockerignoreExcludesSecretsBuildOutputsAndNonRuntimeDirectories() throws IOException {
        String dockerignore = Files.readString(Path.of(".dockerignore"));

        assertThat(dockerignore)
                .contains("target/")
                .contains(".git/")
                .contains(".env")
                .contains(".env.*")
                .contains("docs/")
                .contains("load-tests/")
                .contains(".github/")
                .contains(".agents/");
    }
}
