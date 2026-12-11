/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.config;

import com.yicore.server.YicoreApplication;
import org.apache.ibatis.annotations.Mapper;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.annotation.MapperScan;

import java.io.IOException;
import java.lang.annotation.Annotation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InteractionSecurityConfigurationTest {

    private final Path repository = findRepository();

    @Test
    void applicationScansAllEngineMapperPackages() {
        MapperScan[] mapperScans = YicoreApplication.class.getAnnotationsByType(MapperScan.class);

        assertEquals(2, mapperScans.length);
        MapperScan defaultScan = scanUsing(mapperScans, Annotation.class);
        MapperScan referenceScan = scanUsing(mapperScans, Mapper.class);

        assertEquals(Set.of(
                        "com.yicore.engine.mapper",
                        "com.yicore.engine.interaction.mapper"),
                Set.of(defaultScan.value()));
        assertEquals(Set.of("com.yicore.engine.reference"),
                Set.of(referenceScan.value()));
    }

    @Test
    void deploymentExternalizesInteractionMasterKey() throws IOException {
        String application = read("yicore-server/src/main/resources/application.yml");
        String compose = read("docker-compose.yml");
        String environment = read(".env.example");

        assertTrue(application.contains(
                "master-key: ${YICORE_INTERACTION_MASTER_KEY:}"));
        assertTrue(compose.contains(
                "YICORE_INTERACTION_MASTER_KEY: ${YICORE_INTERACTION_MASTER_KEY:-}"));
        assertTrue(environment.lines()
                .anyMatch("YICORE_INTERACTION_MASTER_KEY="::equals));
    }

    @Test
    void callbackDocumentationMatchesTheCurrentTargetValidationModel() throws IOException {
        String configuration = read("docs/configuration.md")
                + read("docs/configuration_EN.md");
        String security = read("docs/security.md")
                + read("docs/security_EN.md");
        String allDocumentation = configuration + security;

        assertFalse(allDocumentation.contains(
                "yicore.execution.callback.allowed-hosts"));
        assertTrue(allDocumentation.contains("callbackOrigin"));
        assertTrue(allDocumentation.contains("callbackPath"));
        assertTrue(allDocumentation.contains("DNS"));
    }

    private String read(String relative) throws IOException {
        return Files.readString(repository.resolve(relative));
    }

    private static MapperScan scanUsing(
            MapperScan[] mapperScans,
            Class<? extends Annotation> annotationClass) {
        return Arrays.stream(mapperScans)
                .filter(scan -> scan.annotationClass() == annotationClass)
                .findFirst()
                .orElseThrow();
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
