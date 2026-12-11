/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ScriptHostConfigTest {
    @TempDir
    Path tempDir;

    @Test
    void poolDefaultsAreStable() {
        WorkerPoolConfig config = WorkerPoolConfig.defaults();

        assertEquals(1, config.minIdlePerLanguage());
        assertEquals(4, config.maxWorkersPerLanguage());
        assertEquals(64, config.maxQueueSizePerLanguage());
        assertEquals(5_000, config.queueTimeoutMs());
        assertEquals(300_000, config.maxExecutionTimeoutMs());
        assertEquals(5_000, config.workerStartupTimeoutMs());
        assertEquals(100, config.workerMaxExecutions());
        assertEquals(600_000, config.workerMaxLifetimeMs());
        assertEquals(60_000, config.workerIdleTimeoutMs());
        assertEquals(5_000, config.workerKillWaitMs());
        assertEquals(5_000, config.shutdownGraceMs());
        assertEquals(262_144, config.maxScriptBytes());
        assertEquals(1_048_576, config.maxInputBytes());
        assertEquals(1_048_576, config.maxOutputBytes());
        assertEquals(2_097_152, config.maxProtocolLineBytes());
        assertEquals(65_536, config.maxStderrBytesPerRequest());
    }

    @Test
    void everyPoolLimitMustBePositive() {
        List<Supplier<WorkerPoolConfig>> invalid = List.of(
                () -> pool(0, 4, 64, 1_000, 5_000, 100, 600_000, 60_000, 5_000, 5_000, 262_144, 1_048_576, 1_048_576, 2_097_152, 65_536),
                () -> pool(1, 0, 64, 1_000, 5_000, 100, 600_000, 60_000, 5_000, 5_000, 262_144, 1_048_576, 1_048_576, 2_097_152, 65_536),
                () -> pool(1, 4, 0, 1_000, 5_000, 100, 600_000, 60_000, 5_000, 5_000, 262_144, 1_048_576, 1_048_576, 2_097_152, 65_536),
                () -> pool(1, 4, 64, 0, 5_000, 100, 600_000, 60_000, 5_000, 5_000, 262_144, 1_048_576, 1_048_576, 2_097_152, 65_536),
                () -> pool(1, 4, 64, 1_000, 0, 100, 600_000, 60_000, 5_000, 5_000, 262_144, 1_048_576, 1_048_576, 2_097_152, 65_536),
                () -> pool(1, 4, 64, 1_000, 5_000, 0, 600_000, 60_000, 5_000, 5_000, 262_144, 1_048_576, 1_048_576, 2_097_152, 65_536),
                () -> pool(1, 4, 64, 1_000, 5_000, 100, 0, 60_000, 5_000, 5_000, 262_144, 1_048_576, 1_048_576, 2_097_152, 65_536),
                () -> pool(1, 4, 64, 1_000, 5_000, 100, 600_000, 0, 5_000, 5_000, 262_144, 1_048_576, 1_048_576, 2_097_152, 65_536),
                () -> pool(1, 4, 64, 1_000, 5_000, 100, 600_000, 60_000, 0, 5_000, 262_144, 1_048_576, 1_048_576, 2_097_152, 65_536),
                () -> pool(1, 4, 64, 1_000, 5_000, 100, 600_000, 60_000, 5_000, 0, 262_144, 1_048_576, 1_048_576, 2_097_152, 65_536),
                () -> pool(1, 4, 64, 1_000, 5_000, 100, 600_000, 60_000, 5_000, 5_000, 0, 1_048_576, 1_048_576, 2_097_152, 65_536),
                () -> pool(1, 4, 64, 1_000, 5_000, 100, 600_000, 60_000, 5_000, 5_000, 262_144, 0, 1_048_576, 2_097_152, 65_536),
                () -> pool(1, 4, 64, 1_000, 5_000, 100, 600_000, 60_000, 5_000, 5_000, 262_144, 1_048_576, 0, 2_097_152, 65_536),
                () -> pool(1, 4, 64, 1_000, 5_000, 100, 600_000, 60_000, 5_000, 5_000, 262_144, 1_048_576, 1_048_576, 0, 65_536),
                () -> pool(1, 4, 64, 1_000, 5_000, 100, 600_000, 60_000, 5_000, 5_000, 262_144, 1_048_576, 1_048_576, 2_097_152, 0)
        );

        invalid.forEach(factory -> assertThrows(IllegalArgumentException.class, factory::get));
    }

    @Test
    void poolRejectsCrossFieldViolations() {
        assertThrows(IllegalArgumentException.class,
                () -> pool(-1, 4, 64, 1_000, 5_000, 100, 600_000, 60_000, 5_000, 5_000, 262_144, 1_048_576, 1_048_576, 2_097_152, 65_536));
        assertThrows(IllegalArgumentException.class,
                () -> pool(1, 4, 64, -1, 5_000, 100, 600_000, 60_000, 5_000, 5_000, 262_144, 1_048_576, 1_048_576, 2_097_152, 65_536));
        assertThrows(IllegalArgumentException.class,
                () -> pool(5, 4, 64, 1_000, 5_000, 100, 600_000, 60_000, 5_000, 5_000, 262_144, 1_048_576, 1_048_576, 2_097_152, 65_536));
        assertThrows(IllegalArgumentException.class,
                () -> pool(1, 4, 64, 1_000, 5_000, 100, 600_000, 60_000, 5_001, 5_000, 262_144, 1_048_576, 1_048_576, 2_097_152, 65_536));
    }

    @Test
    void processConfigRequiresRegularExecutablesAndCopiesAllowlist() throws Exception {
        Path javaExecutable = Files.createFile(tempDir.resolve("java.exe"));
        Path workerJar = Files.createFile(tempDir.resolve("worker.jar"));
        Path workers = Files.createDirectory(tempDir.resolve("workers"));
        Set<String> allowlist = new java.util.HashSet<>(Set.of("SystemRoot"));

        ProcessLaunchConfig config = new ProcessLaunchConfig(javaExecutable, workerJar, workers, 128, allowlist);
        allowlist.add("DATABASE_PASSWORD");

        assertEquals(Set.of("SystemRoot"), config.environmentAllowlist());
        assertThrows(UnsupportedOperationException.class, () -> config.environmentAllowlist().add("LANG"));
        assertThrows(IllegalArgumentException.class,
                () -> new ProcessLaunchConfig(tempDir, workerJar, workers, 128, Set.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new ProcessLaunchConfig(javaExecutable, tempDir, workers, 128, Set.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new ProcessLaunchConfig(javaExecutable, workerJar, workers, 0, Set.of()));
    }

    @Test
    void selectedModeRequiresItsLaunchConfiguration() throws Exception {
        WorkerPoolConfig pool = WorkerPoolConfig.defaults();
        ProcessLaunchConfig process = validProcessConfig();
        ContainerLaunchConfig container = validContainerConfig();

        ScriptHostConfig processHost = new ScriptHostConfig(WorkerMode.PROCESS, pool, process, null);
        ScriptHostConfig containerHost = new ScriptHostConfig(WorkerMode.CONTAINER, pool, null, container);

        assertNull(processHost.container());
        assertNull(containerHost.process());
        assertThrows(IllegalArgumentException.class,
                () -> new ScriptHostConfig(WorkerMode.PROCESS, pool, null, container));
        assertThrows(IllegalArgumentException.class,
                () -> new ScriptHostConfig(WorkerMode.CONTAINER, pool, process, null));
        assertThrows(NullPointerException.class,
                () -> new ScriptHostConfig(null, pool, process, null));
        assertThrows(NullPointerException.class,
                () -> new ScriptHostConfig(WorkerMode.PROCESS, null, process, null));
    }

    private ProcessLaunchConfig validProcessConfig() throws Exception {
        Path javaExecutable = Files.createFile(tempDir.resolve("valid-java.exe"));
        Path workerJar = Files.createFile(tempDir.resolve("valid-worker.jar"));
        Path workers = Files.createDirectory(tempDir.resolve("valid-workers"));
        return new ProcessLaunchConfig(javaExecutable, workerJar, workers, 128, Set.of());
    }

    private static ContainerLaunchConfig validContainerConfig() {
        return new ContainerLaunchConfig("worker:latest", true, true, true, true,
                134_217_728, 1.0, 64, 67_108_864);
    }

    private static WorkerPoolConfig pool(
            int minIdlePerLanguage,
            int maxWorkersPerLanguage,
            int maxQueueSizePerLanguage,
            long queueTimeoutMs,
            long workerStartupTimeoutMs,
            int workerMaxExecutions,
            long workerMaxLifetimeMs,
            long workerIdleTimeoutMs,
            long workerKillWaitMs,
            long shutdownGraceMs,
            long maxScriptBytes,
            long maxInputBytes,
            long maxOutputBytes,
            int maxProtocolLineBytes,
            int maxStderrBytesPerRequest
    ) {
        return new WorkerPoolConfig(minIdlePerLanguage, maxWorkersPerLanguage,
                maxQueueSizePerLanguage, queueTimeoutMs, workerStartupTimeoutMs,
                workerMaxExecutions, workerMaxLifetimeMs, workerIdleTimeoutMs,
                workerKillWaitMs, shutdownGraceMs, maxScriptBytes, maxInputBytes,
                maxOutputBytes, maxProtocolLineBytes, maxStderrBytesPerRequest, 300_000);
    }
}
