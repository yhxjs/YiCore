/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.config;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

class OpenTelemetryConfigurationTest {

    private final Path repository = findRepository();

    @Test
    void serverUsesTheOpenTelemetrySpringBootStarter() throws IOException {
        String rootPom = Files.readString(repository.resolve("pom.xml"));
        String serverPom = Files.readString(repository.resolve("yicore-server/pom.xml"));

        assertTrue(rootPom.contains("opentelemetry-instrumentation-bom"));
        assertTrue(serverPom.contains("<artifactId>opentelemetry-spring-boot-starter</artifactId>"));
    }

    @Test
    void tracesMetricsAndLogsShareTheOtlpPipeline() throws IOException {
        String application = Files.readString(repository.resolve(
                "yicore-server/src/main/resources/application.yml")).replace("\r\n", "\n");

        assertTrue(application.contains("traces:\n    exporter: ${OTEL_TRACES_EXPORTER:otlp}"));
        assertTrue(application.contains("metrics:\n    exporter: ${OTEL_METRICS_EXPORTER:otlp}"));
        assertTrue(application.contains("logs:\n    exporter: ${OTEL_LOGS_EXPORTER:otlp}"));
        assertTrue(application.contains("micrometer:\n      enabled: true"));
        assertTrue(application.contains("disabled: ${OTEL_SDK_DISABLED:true}"));
    }

    private static Path findRepository() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null) {
            if (Files.isRegularFile(current.resolve("pom.xml"))
                    && Files.isDirectory(current.resolve("yicore-server"))) {
                return current;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("YiCore repository root not found");
    }
}
