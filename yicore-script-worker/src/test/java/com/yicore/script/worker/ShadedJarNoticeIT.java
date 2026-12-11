/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.worker;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShadedJarNoticeIT {

    @Test
    void shadedJarPreservesMultiReleaseRuntimeClasses() throws IOException {
        try (ZipFile zipFile = new ZipFile(Path.of(System.getProperty("workerJar")).toFile())) {
            try (var input = zipFile.getInputStream(zipFile.getEntry("META-INF/MANIFEST.MF"))) {
                assertEquals("true", new Manifest(input).getMainAttributes().getValue("Multi-Release"),
                        "GraalJS requires version-specific Truffle runtime classes in the shaded JAR");
            }
            assertTrue(zipFile.stream().anyMatch(entry -> entry.getName().startsWith("META-INF/versions/")
                    && entry.getName().contains("com/oracle/truffle/")),
                    "shading must preserve version-specific Truffle classes");
        }
    }

    @Test
    void shadedJarContainsThirdPartyNotices() throws IOException {
        Path workerJar = Path.of(System.getProperty("workerJar"));

        try (ZipFile zipFile = new ZipFile(workerJar.toFile())) {
            ZipEntry noticeEntry = zipFile.getEntry("META-INF/NOTICE");
            assertNotNull(noticeEntry, "shaded JAR must contain META-INF/NOTICE");
            String notice = new String(
                    zipFile.getInputStream(noticeEntry).readAllBytes(),
                    StandardCharsets.UTF_8);

            assertAll(
                    () -> assertTrue(notice.contains("Jackson JSON processor"),
                            "NOTICE must retain Jackson attribution"),
                    () -> assertTrue(notice.contains("Apache Groovy"),
                            "NOTICE must retain Apache Groovy attribution"),
                    () -> assertTrue(notice.contains("ANTLR4"),
                            "NOTICE must retain ANTLR4 attribution"));
        }
    }
}
