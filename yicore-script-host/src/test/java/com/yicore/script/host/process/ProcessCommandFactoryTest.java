/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host.process;

import com.yicore.script.host.config.ProcessLaunchConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProcessCommandFactoryTest {
    @TempDir
    Path tempDir;

    private Path javaExecutable;
    private Path workerJar;
    private Path tempRoot;

    @BeforeEach
    void createFiles() throws Exception {
        javaExecutable = Files.createFile(tempDir.resolve("java.exe"));
        workerJar = Files.createFile(tempDir.resolve("worker.jar"));
        tempRoot = Files.createDirectory(tempDir.resolve("workers"));
    }

    @Test
    void buildsExactGroovyAndJsArgumentArraysWithoutShell() throws Exception {
        ProcessCommandFactory factory = factory(Set.of());
        Path first = Files.createDirectory(tempRoot.resolve("first"));
        Path second = Files.createDirectory(tempRoot.resolve("second"));

        assertEquals(List.of(javaExecutable.toString(), "-Xmx128m", "-jar",
                        workerJar.toString(), "--language=groovy"),
                factory.create("groovy", first).arguments());
        assertEquals(List.of(javaExecutable.toString(), "-Xmx128m",
                        "-XX:+UnlockExperimentalVMOptions", "-XX:+EnableJVMCI", "-jar",
                        workerJar.toString(), "--language=js"),
                factory.create("js", second).arguments());
    }

    @Test
    void rejectsUnknownLanguageAndWorkingDirectoryOutsideRoot() throws Exception {
        ProcessCommandFactory factory = factory(Set.of());
        Path inside = Files.createDirectory(tempRoot.resolve("inside"));
        Path outside = Files.createDirectory(tempDir.resolve("outside"));

        assertThrows(IllegalArgumentException.class, () -> factory.create("ruby", inside));
        assertThrows(IllegalArgumentException.class, () -> factory.create("groovy", outside));
    }

    @Test
    void clearsEnvironmentAndCopiesOnlyApprovedAllowlistedVariables() throws Exception {
        ProcessCommandFactory factory = factory(Set.of("SystemRoot", "LANG", "LC_ALL", "TZ", "DATABASE_PASSWORD"));
        Path workingDirectory = Files.createDirectory(tempRoot.resolve("environment"));

        ProcessCommand command = factory.create("js", workingDirectory);

        assertFalse(command.environment().containsKey("DATABASE_PASSWORD"));
        assertTrue(command.environment().keySet().stream()
                .allMatch(Set.of("SystemRoot", "LANG", "LC_ALL", "TZ")::contains));
        System.getenv().forEach((name, value) -> {
            if (Set.of("SystemRoot", "LANG", "LC_ALL", "TZ").contains(name)) {
                assertEquals(value, command.environment().get(name));
            }
        });
    }

    @Test
    void commandOwnsImmutableCopies() {
        ArrayList<String> arguments = new ArrayList<>(List.of("java", "-version"));
        HashMap<String, String> environment = new HashMap<>(java.util.Map.of("LANG", "C"));
        ProcessCommand command = new ProcessCommand(arguments, environment, tempRoot);

        arguments.add("changed");
        environment.put("DATABASE_PASSWORD", "secret");

        assertEquals(List.of("java", "-version"), command.arguments());
        assertEquals(java.util.Map.of("LANG", "C"), command.environment());
        assertThrows(UnsupportedOperationException.class, () -> command.arguments().add("x"));
        assertThrows(UnsupportedOperationException.class, () -> command.environment().put("TZ", "UTC"));
    }

    private ProcessCommandFactory factory(Set<String> allowlist) {
        return new ProcessCommandFactory(new ProcessLaunchConfig(
                javaExecutable, workerJar, tempRoot, 128, allowlist));
    }
}
