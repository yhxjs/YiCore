/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.support;

import com.yicore.script.api.launch.WorkerLaunchSpec;
import com.yicore.script.api.launch.WorkerLauncher;
import com.yicore.script.api.launch.WorkerProcess;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/** Launches a real Worker JVM from the test classpath without a prebuilt JAR. */
public final class ClasspathWorkerLauncher implements WorkerLauncher {
    private static final String MAIN_CLASS = "com.yicore.script.worker.ScriptWorkerMain";

    private final Path tempRoot;

    public ClasspathWorkerLauncher(Path tempRoot) {
        this.tempRoot = Objects.requireNonNull(tempRoot, "tempRoot")
                .toAbsolutePath()
                .normalize();
    }

    @Override
    public WorkerProcess launch(WorkerLaunchSpec spec) throws IOException {
        Objects.requireNonNull(spec, "spec");
        Path workingDirectory = Files.createTempDirectory(tempRoot, "classpath-worker-");
        try {
            ProcessBuilder builder = new ProcessBuilder(command(spec.language()));
            builder.directory(workingDirectory.toFile());
            String systemRoot = System.getenv("SystemRoot");
            builder.environment().clear();
            if (systemRoot != null) {
                builder.environment().put("SystemRoot", systemRoot);
            }
            return new TestWorkerProcess(builder.start(), workingDirectory);
        } catch (IOException | RuntimeException failure) {
            deleteDirectory(workingDirectory);
            throw failure;
        }
    }

    private static List<String> command(String language) {
        String executable = System.getProperty("os.name", "").startsWith("Windows")
                ? "java.exe" : "java";
        String classpath = System.getProperty("surefire.test.class.path");
        if (classpath == null || classpath.isBlank()) {
            throw new IllegalStateException("surefire.test.class.path is required");
        }
        return List.of(
                Path.of(System.getProperty("java.home"), "bin", executable).toString(),
                "-cp", classpath, MAIN_CLASS, "--language=" + language);
    }

    private static void deleteDirectory(Path directory) throws IOException {
        if (!Files.exists(directory)) {
            return;
        }
        try (var paths = Files.walk(directory)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    private static final class TestWorkerProcess implements WorkerProcess {
        private final Process process;
        private final Path workingDirectory;
        private boolean cleaned;

        private TestWorkerProcess(Process process, Path workingDirectory) {
            this.process = process;
            this.workingDirectory = workingDirectory;
        }

        @Override
        public InputStream stdout() {
            return process.getInputStream();
        }

        @Override
        public OutputStream stdin() {
            return process.getOutputStream();
        }

        @Override
        public InputStream stderr() {
            return process.getErrorStream();
        }

        @Override
        public long pid() {
            return process.pid();
        }

        @Override
        public boolean isAlive() {
            return process.isAlive();
        }

        @Override
        public boolean waitFor(Duration timeout) throws InterruptedException {
            boolean exited = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
            if (exited) {
                cleanup();
            }
            return exited;
        }

        @Override
        public void destroy() {
            process.destroy();
        }

        @Override
        public void destroyForcibly() {
            process.destroyForcibly();
        }

        @Override
        public void close() {
            try {
                if (process.isAlive()) {
                    process.destroyForcibly();
                    process.waitFor(5, TimeUnit.SECONDS);
                }
                cleanup();
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
            }
        }

        private synchronized void cleanup() {
            if (cleaned) {
                return;
            }
            try {
                deleteDirectory(workingDirectory);
                cleaned = true;
            } catch (IOException ignored) {
                // Test cleanup must not replace the request result.
            }
        }
    }
}
