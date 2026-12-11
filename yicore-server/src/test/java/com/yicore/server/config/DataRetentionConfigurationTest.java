/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.config;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

class DataRetentionConfigurationTest {

    private final Path repository = findRepository();

    @Test
    void configurationAndDocumentationDescribeThePermanentArchivePolicy() throws IOException {
        String application = read("yicore-server/src/main/resources/application.yml");
        String environment = read(".env.example");
        String compose = read("docker-compose.yml");
        String observabilityZh = read("docs/observability.md");
        String observabilityEn = read("docs/observability_EN.md");
        String alerts = read("docs/alerts/yicore-alerts.yml");
        String runbookZh = read("docs/data-retention-runbook.md");
        String runbookEn = read("docs/data-retention-runbook_EN.md");

        for (String variable : List.of(
                "YICORE_DATA_RETENTION_ENABLED",
                "YICORE_DATA_RETENTION_CRON",
                "YICORE_DATA_RETENTION_ZONE",
                "YICORE_DATA_RETENTION_BATCH_SIZE",
                "YICORE_DATA_RETENTION_MAX_BATCHES",
                "YICORE_DATA_RETENTION_TROUBLESHOOTING_HOT_DAYS",
                "YICORE_DATA_RETENTION_BUSINESS_HOT_DAYS",
                "YICORE_DATA_RETENTION_AUDIT_HOT_DAYS")) {
            assertTrue(application.contains(variable));
            assertTrue(environment.contains(variable + "="));
            assertTrue(compose.contains(variable + ":"));
            assertTrue(compose.contains("${" + variable + ":-"));
        }
        for (String metric : List.of(
                "yicore.data.retention.rows",
                "yicore.data.retention.failures",
                "yicore.data.retention.oldest.timestamp")) {
            assertTrue(observabilityZh.contains(metric));
            assertTrue(observabilityEn.contains(metric));
        }
        assertTrue(observabilityZh.contains("data-retention-runbook.md"));
        assertTrue(observabilityEn.contains("data-retention-runbook_EN.md"));
        assertTrue(alerts.contains("YiCoreDataRetentionFailure"));
        assertTrue(alerts.contains("YiCoreDataRetentionLag"));
        assertTrue(alerts.contains("YiCoreDataRetentionCountMismatch"));

        for (String required : List.of(
                "DELETE", "TRUNCATE", "DROP PARTITION", "p_future", "backup", "restore",
                "dead-letter")) {
            assertTrue(runbookEn.contains(required), "English runbook must contain " + required);
        }
        for (String required : List.of(
                "DELETE", "TRUNCATE", "DROP PARTITION", "p_future", "备份", "恢复", "死信")) {
            assertTrue(runbookZh.contains(required), "Chinese runbook must contain " + required);
        }
    }

    private String read(String relative) throws IOException {
        return Files.readString(repository.resolve(relative));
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
