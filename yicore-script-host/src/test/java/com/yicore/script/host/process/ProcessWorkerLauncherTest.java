/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host.process;

import com.yicore.script.api.launch.WorkerLaunchSpec;
import com.yicore.script.api.launch.WorkerProcess;
import com.yicore.script.host.config.ProcessLaunchConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.awaitility.Awaitility.await;

class ProcessWorkerLauncherTest {
    @TempDir
    Path tempDir;

    @Test
    void startupSweepPreservesAnOldDirectoryOwnedByALiveWorker() throws Exception {
        ProcessLaunchConfig launchConfig = config();
        ProcessWorkerLauncher launcher = new ProcessWorkerLauncher(launchConfig);
        try (WorkerProcess worker = launcher.launch(new WorkerLaunchSpec("live-worker", "js"))) {
            Path directory;
            try (var directories = Files.list(launchConfig.tempRoot())) {
                directory = directories.findFirst().orElseThrow();
            }
            Path payload = Files.writeString(directory.resolve("active-data"), "still in use");
            Files.setLastModifiedTime(directory,
                    FileTime.from(Instant.now().minus(Duration.ofHours(2))));

            new ProcessWorkerLauncher(launchConfig);

            assertTrue(worker.isAlive());
            assertTrue(Files.exists(payload), "another launcher must not delete a live worker's files");
        }
    }

    @Test
    void startupSweepPreservesDirectoriesWithoutReliableOwnership() throws Exception {
        ProcessLaunchConfig launchConfig = config();
        for (String marker : new String[] {"", "incomplete", "0\n2026-01-01T00:00:00Z", "12\ninvalid-time"}) {
            Path directory = Files.createTempDirectory(launchConfig.tempRoot(), "worker-");
            Path payload = Files.writeString(directory.resolve("active-data"), "unknown owner");
            if (!marker.isEmpty()) {
                Files.writeString(directory.resolve(".worker-owner"), marker);
            }
            Files.setLastModifiedTime(directory,
                    FileTime.from(Instant.now().minus(Duration.ofHours(2))));

            new ProcessWorkerLauncher(launchConfig);

            assertTrue(Files.exists(payload), "missing or invalid ownership must preserve the directory");
        }
    }

    @Test
    void startupSweepDeletesAnOldDirectoryAfterItsOwnerExits() throws Exception {
        ProcessLaunchConfig launchConfig = config();
        byte[] ownership;
        ProcessWorkerLauncher launcher = new ProcessWorkerLauncher(launchConfig);
        try (WorkerProcess worker = launcher.launch(new WorkerLaunchSpec("exiting-worker", "js"))) {
            Path ownedDirectory;
            try (var directories = Files.list(launchConfig.tempRoot())) {
                ownedDirectory = directories.findFirst().orElseThrow();
            }
            Path marker = ownedDirectory.resolve(".worker-owner");
            assertTrue(Files.isRegularFile(marker), "launched workers must record ownership for crash recovery");
            ownership = Files.readAllBytes(marker);
        }
        Path directory = Files.createDirectory(launchConfig.tempRoot().resolve("worker-exited"));
        Files.write(directory.resolve(".worker-owner"), ownership);
        Files.setLastModifiedTime(directory,
                FileTime.from(Instant.now().minus(Duration.ofHours(2))));

        new ProcessWorkerLauncher(launchConfig);

        assertFalse(Files.exists(directory));
    }

    @Test
    void startupSweepDoesNotMistakeAReusedPidForTheOriginalOwner() throws Exception {
        ProcessLaunchConfig launchConfig = config();
        Path directory = Files.createDirectory(launchConfig.tempRoot().resolve("worker-reused-pid"));
        ProcessHandle current = ProcessHandle.current();
        Instant previousStart = current.info().startInstant().orElseThrow().minusSeconds(1);
        Files.writeString(directory.resolve(".worker-owner"), current.pid() + "\n" + previousStart);
        Files.setLastModifiedTime(directory,
                FileTime.from(Instant.now().minus(Duration.ofHours(2))));

        new ProcessWorkerLauncher(launchConfig);

        assertTrue(current.isAlive());
        assertFalse(Files.exists(directory));
    }

    @Test
    void eachWorkerUsesAnIndependentDirectoryAndCloseCleansIt() throws Exception {
        ProcessWorkerLauncher launcher = new ProcessWorkerLauncher(config());

        WorkerProcess first = launcher.launch(new WorkerLaunchSpec("worker-1", "js"));
        WorkerProcess second = launcher.launch(new WorkerLaunchSpec("worker-2", "js"));
        Path[] workingDirectories;
        try (var directories = Files.list(tempDir.resolve("workers"))) {
            workingDirectories = directories.toArray(Path[]::new);
        }

        assertEquals(2, workingDirectories.length);
        assertNotEquals(workingDirectories[0], workingDirectories[1]);
        first.close();
        second.close();
        assertFalse(Files.exists(workingDirectories[0]));
        assertFalse(Files.exists(workingDirectories[1]));
    }

    @Test
    void waitingForExitCleansTheWorkerDirectory() throws Exception {
        ProcessWorkerLauncher launcher = new ProcessWorkerLauncher(config());
        WorkerProcess worker = launcher.launch(new WorkerLaunchSpec("worker-1", "groovy"));
        Path workingDirectory;
        try (var directories = Files.list(tempDir.resolve("workers"))) {
            workingDirectory = directories.findFirst().orElseThrow();
        }

        assertTrue(worker.waitFor(Duration.ofSeconds(10)));
        assertFalse(worker.isAlive());
        assertFalse(Files.exists(workingDirectory));
    }

    @Test
    void launchedProcessReceivesOnlyTheApprovedAllowlistedEnvironment() throws Exception {
        ProcessWorkerLauncher launcher = new ProcessWorkerLauncher(config());
        Set<String> expected = System.getenv("SystemRoot") == null
                ? Set.of() : Set.of("SystemRoot");

        try (WorkerProcess worker = launcher.launch(new WorkerLaunchSpec("worker-1", "groovy"))) {
            Set<String> actual = new String(worker.stdout().readAllBytes(), StandardCharsets.UTF_8)
                    .lines()
                    .filter(line -> !line.isBlank())
                    .collect(Collectors.toUnmodifiableSet());

            assertEquals(expected, actual);
        }
    }

    @Test
    void naturalExitCleansDirectoryWithoutLifecyclePolling() throws Exception {
        ProcessWorkerLauncher launcher = new ProcessWorkerLauncher(config());
        WorkerProcess worker = launcher.launch(new WorkerLaunchSpec("worker-1", "groovy"));
        Path workingDirectory;
        try (var directories = Files.list(tempDir.resolve("workers"))) {
            workingDirectory = directories.findFirst().orElseThrow();
        }

        try {
            worker.stdout().readAllBytes();
            assertTrue(waitUntilDeleted(workingDirectory, Duration.ofSeconds(5)));
        } finally {
            worker.close();
        }
    }

    @Test
    void cleanupFailureDoesNotReplaceTheProcessTerminalState() throws Exception {
        Path closedDirectory;
        try (FileSystem fileSystem = FileSystems.newFileSystem(
                tempDir.resolve("worker.zip"), Map.of("create", "true"))) {
            closedDirectory = Files.createDirectory(fileSystem.getPath("worker"));
        }
        String executableName = System.getProperty("os.name").startsWith("Windows")
                ? "java.exe" : "java";
        Process process = new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", executableName).toString(),
                "-version").start();
        assertTrue(process.waitFor(10, TimeUnit.SECONDS));
        LocalWorkerProcess worker = new LocalWorkerProcess(process, closedDirectory);

        assertTrue(assertDoesNotThrow(() -> worker.waitFor(Duration.ZERO)));
    }

    @Test
    void localWorkerProcessDoesNotExposeTheRawProcess() {
        assertTrue(Arrays.stream(LocalWorkerProcess.class.getMethods())
                .noneMatch(method -> method.getReturnType() == Process.class));
    }

    private ProcessLaunchConfig config() throws Exception {
        String executableName = System.getProperty("os.name").startsWith("Windows")
                ? "java.exe" : "java";
        Path javaExecutable = Path.of(System.getProperty("java.home"), "bin", executableName);
        Path workerJar = createWorkerJar();
        Path workers = Files.createDirectory(tempDir.resolve("workers"));
        return new ProcessLaunchConfig(javaExecutable, workerJar, workers, 128, Set.of("SystemRoot"));
    }

    private Path createWorkerJar() throws Exception {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS,
                ProcessWorkerLauncherTestMain.class.getName());
        String classEntry = ProcessWorkerLauncherTestMain.class.getName().replace('.', '/') + ".class";
        Path workerJar = tempDir.resolve("worker.jar");
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(workerJar), manifest);
             var classBytes = ProcessWorkerLauncherTestMain.class.getResourceAsStream(
                     "/" + classEntry)) {
            jar.putNextEntry(new JarEntry(classEntry));
            classBytes.transferTo(jar);
            jar.closeEntry();
        }
        return workerJar;
    }

    private static boolean waitUntilDeleted(Path path, Duration timeout) {
        // Awaitility 有界轮询替代手工 deadline + Thread.sleep 循环；
        // until 超时抛 ConditionTimeoutError，走到返回即目录已删除。
        await()
                .atMost(timeout)
                .pollDelay(Duration.ofMillis(10))
                .until(() -> !Files.exists(path));
        return true;
    }
}

final class ProcessWorkerLauncherTestMain {
    private ProcessWorkerLauncherTestMain() {
    }

    public static void main(String[] arguments) throws Exception {
        if (arguments.length == 1 && "--language=js".equals(arguments[0])) {
            Thread.sleep(30_000);
            return;
        }
        Thread.sleep(200);
        System.out.print(String.join("\n", new TreeSet<>(System.getenv().keySet())));
    }
}
