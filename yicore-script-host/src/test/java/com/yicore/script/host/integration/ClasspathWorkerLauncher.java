/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host.integration;

import com.yicore.script.api.launch.WorkerLaunchSpec;
import com.yicore.script.api.launch.WorkerLauncher;
import com.yicore.script.api.launch.WorkerProcess;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

final class ClasspathWorkerLauncher implements WorkerLauncher {
    private static final String MAIN_CLASS = "com.yicore.script.worker.ScriptWorkerMain";

    private final Path tempRoot;
    private final Map<Long, LaunchedProcess> processes = new ConcurrentHashMap<>();
    private final Map<String, Long> lastStartedPids = new ConcurrentHashMap<>();
    private final Map<String, Fault> nextFaults = new ConcurrentHashMap<>();

    ClasspathWorkerLauncher(Path tempRoot) {
        this.tempRoot = Objects.requireNonNull(tempRoot, "tempRoot")
                .toAbsolutePath()
                .normalize();
    }

    @Override
    public WorkerProcess launch(WorkerLaunchSpec spec) throws IOException {
        Objects.requireNonNull(spec, "spec");
        Path workingDirectory = Files.createTempDirectory(tempRoot, "classpath-worker-");
        Process process = null;
        try {
            ProcessBuilder builder = new ProcessBuilder(command(spec.language()));
            builder.directory(workingDirectory.toFile());
            String systemRoot = System.getenv("SystemRoot");
            builder.environment().clear();
            if (systemRoot != null) {
                builder.environment().put("SystemRoot", systemRoot);
            }
            process = builder.start();
            lastStartedPids.put(spec.language(), process.pid());
            Fault fault = nextFaults.remove(spec.language());
            if (fault == Fault.FAIL_AFTER_START) {
                throw new IllegalStateException("Injected failure after worker start");
            }
            LaunchedProcess launched = new LaunchedProcess(process, spec.language());
            processes.put(process.pid(), launched);
            return new ClasspathWorkerProcess(
                    process,
                    workingDirectory,
                    launched,
                    fault
            );
        } catch (IOException | RuntimeException failure) {
            terminateAfterFailedLaunch(process);
            if (process != null) {
                processes.remove(process.pid());
            }
            try {
                deleteDirectory(workingDirectory);
            } catch (IOException cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }
    }

    Set<Long> alivePids() {
        Set<Long> alive = ConcurrentHashMap.newKeySet();
        processes.forEach((pid, launched) -> {
            if (launched.process.isAlive()) {
                alive.add(pid);
            }
        });
        return Set.copyOf(alive);
    }

    long onlyAlivePid(String language) {
        List<Long> alive = processes.entrySet().stream()
                .filter(entry -> entry.getValue().language.equals(language))
                .filter(entry -> entry.getValue().process.isAlive())
                .map(Map.Entry::getKey)
                .toList();
        if (alive.size() != 1) {
            throw new AssertionError("Expected one alive " + language + " worker but found " + alive);
        }
        return alive.getFirst();
    }

    boolean isAlive(long pid) {
        LaunchedProcess launched = processes.get(pid);
        return launched != null && launched.process.isAlive();
    }

    int executionCount(long pid) {
        LaunchedProcess launched = processes.get(pid);
        if (launched == null) {
            throw new AssertionError("Unknown worker pid " + pid);
        }
        return launched.executions.get();
    }

    boolean awaitExecutionCount(long pid, int expected, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (executionCount(pid) >= expected) {
                return true;
            }
            try {
                TimeUnit.MILLISECONDS.sleep(10);
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return executionCount(pid) >= expected;
    }

    void exitNextWorkerOnExecute(String language) {
        setNextFault(language, Fault.EXIT_ON_EXECUTE);
    }

    void polluteNextWorkerResponse(String language) {
        setNextFault(language, Fault.POLLUTE_RESPONSE);
    }

    void failNextLaunchAfterStart(String language) {
        setNextFault(language, Fault.FAIL_AFTER_START);
    }

    long lastStartedPid(String language) {
        Long pid = lastStartedPids.get(language);
        if (pid == null) {
            throw new AssertionError("No worker was started for " + language);
        }
        return pid;
    }

    private void setNextFault(String language, Fault fault) {
        if (!"groovy".equals(language) && !"js".equals(language)) {
            throw new IllegalArgumentException("unsupported worker language");
        }
        if (nextFaults.putIfAbsent(language, fault) != null) {
            throw new IllegalStateException("a fault is already configured for " + language);
        }
    }

    private static List<String> command(String language) {
        String javaHome = System.getenv("JAVA_HOME");
        if (javaHome == null || javaHome.isBlank()) {
            throw new IllegalStateException("JAVA_HOME is required for process integration tests");
        }
        String executable = System.getProperty("os.name", "").startsWith("Windows")
                ? "java.exe"
                : "java";
        String classpath = System.getProperty("surefire.test.class.path");
        if (classpath == null || classpath.isBlank()) {
            throw new IllegalStateException("surefire.test.class.path is required");
        }
        List<String> command = new ArrayList<>();
        command.add(Path.of(javaHome, "bin", executable).toString());
        command.add("-cp");
        command.add(classpath);
        command.add(MAIN_CLASS);
        command.add("--language=" + language);
        return List.copyOf(command);
    }

    private static void deleteDirectory(Path directory) throws IOException {
        // 与真实 LocalWorkerProcess 相同：Windows 进程退出后的目录句柄可能稍后释放。
        for (int attempt = 0; attempt < 20; attempt++) {
            try {
                deleteDirectoryOnce(directory);
                return;
            } catch (FileSystemException failure) {
                if (attempt == 19) throw failure;
                try {
                    TimeUnit.MILLISECONDS.sleep(25);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    failure.addSuppressed(interrupted);
                    throw failure;
                }
            }
        }
    }

    private static void deleteDirectoryOnce(Path directory) throws IOException {
        if (!Files.exists(directory)) {
            return;
        }
        try (var paths = Files.walk(directory)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    private static void terminateAfterFailedLaunch(Process process) {
        if (process == null) {
            return;
        }
        boolean interrupted = false;
        try {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
            try {
                process.waitFor(5, TimeUnit.SECONDS);
            } catch (InterruptedException failure) {
                interrupted = true;
            }
            if (!process.isAlive()) {
                closeQuietly(process.getInputStream());
                closeQuietly(process.getOutputStream());
                closeQuietly(process.getErrorStream());
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static void closeQuietly(AutoCloseable closeable) {
        try {
            closeable.close();
        } catch (Exception ignored) {
            // Test cleanup must not replace the launch failure.
        }
    }

    private static final class ClasspathWorkerProcess implements WorkerProcess {
        private final Process process;
        private final Path workingDirectory;
        private final InputStream stdout;
        private final OutputStream stdin;
        private boolean cleaned;

        private ClasspathWorkerProcess(
                Process process,
                Path workingDirectory,
                LaunchedProcess launched,
                Fault configuredFault
        ) {
            this.process = process;
            this.workingDirectory = workingDirectory;
            Fault fault = configuredFault == null ? Fault.NONE : configuredFault;
            AtomicBoolean pollutionArmed = new AtomicBoolean();
            this.stdout = new PollutingInputStream(process.getInputStream(), pollutionArmed);
            this.stdin = new TrackingOutputStream(
                    process.getOutputStream(), process, launched.executions, fault, pollutionArmed);
            process.onExit().thenRun(this::cleanupQuietly);
        }

        @Override
        public InputStream stdout() {
            return stdout;
        }

        @Override
        public OutputStream stdin() {
            return stdin;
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
                cleanupQuietly();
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
            if (process.isAlive()) {
                process.destroyForcibly();
                try {
                    process.waitFor(5, TimeUnit.SECONDS);
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                }
            }
            if (!process.isAlive()) {
                cleanupQuietly();
            }
        }

        private synchronized void cleanupQuietly() {
            if (cleaned) return;
            closeQuietly(process.getInputStream());
            closeQuietly(process.getOutputStream());
            closeQuietly(process.getErrorStream());
            try {
                deleteDirectory(workingDirectory);
                cleaned = true;
            } catch (IOException failure) {
                System.getLogger(ClasspathWorkerLauncher.class.getName()).log(
                        System.Logger.Level.WARNING, "Failed to clean test worker directory", failure);
            }
        }
    }

    private static final class TrackingOutputStream extends OutputStream {
        private final OutputStream delegate;
        private final Process process;
        private final AtomicInteger executions;
        private final Fault fault;
        private final AtomicBoolean pollutionArmed;
        private boolean dirty;
        private boolean faultTriggered;

        private TrackingOutputStream(
                OutputStream delegate,
                Process process,
                AtomicInteger executions,
                Fault fault,
                AtomicBoolean pollutionArmed
        ) {
            this.delegate = delegate;
            this.process = process;
            this.executions = executions;
            this.fault = fault;
            this.pollutionArmed = pollutionArmed;
        }

        @Override
        public void write(int value) throws IOException {
            delegate.write(value);
            dirty = true;
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
            delegate.write(bytes, offset, length);
            dirty = true;
        }

        @Override
        public void flush() throws IOException {
            delegate.flush();
            if (!dirty) {
                return;
            }
            dirty = false;
            executions.incrementAndGet();
            if (faultTriggered) {
                return;
            }
            faultTriggered = true;
            if (fault == Fault.POLLUTE_RESPONSE) {
                pollutionArmed.set(true);
            } else if (fault == Fault.EXIT_ON_EXECUTE) {
                process.destroyForcibly();
                try {
                    process.waitFor(5, TimeUnit.SECONDS);
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Interrupted while terminating test worker", failure);
                }
            }
        }

        @Override
        public void close() throws IOException {
            delegate.close();
        }
    }

    private static final class PollutingInputStream extends InputStream {
        private static final byte[] POLLUTION = "{not-json}\n".getBytes(StandardCharsets.UTF_8);

        private final InputStream delegate;
        private final AtomicBoolean pollutionArmed;
        private boolean readyRead;
        private int pollutionOffset;

        private PollutingInputStream(InputStream delegate, AtomicBoolean pollutionArmed) {
            this.delegate = delegate;
            this.pollutionArmed = pollutionArmed;
        }

        @Override
        public int read() throws IOException {
            if (readyRead && pollutionArmed.get() && pollutionOffset < POLLUTION.length) {
                return POLLUTION[pollutionOffset++] & 0xff;
            }
            int value = delegate.read();
            if (!readyRead && value == '\n') {
                readyRead = true;
            }
            return value;
        }

        @Override
        public int available() throws IOException {
            if (readyRead && pollutionArmed.get() && pollutionOffset < POLLUTION.length) {
                return POLLUTION.length - pollutionOffset;
            }
            return delegate.available();
        }

        @Override
        public void close() throws IOException {
            delegate.close();
        }
    }

    private static final class LaunchedProcess {
        private final Process process;
        private final String language;
        private final AtomicInteger executions = new AtomicInteger();

        private LaunchedProcess(Process process, String language) {
            this.process = process;
            this.language = language;
        }
    }

    private enum Fault {
        NONE,
        EXIT_ON_EXECUTE,
        POLLUTE_RESPONSE,
        FAIL_AFTER_START
    }
}
