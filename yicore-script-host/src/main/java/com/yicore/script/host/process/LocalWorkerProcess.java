/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host.process;

import com.yicore.script.api.launch.WorkerProcess;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

public final class LocalWorkerProcess implements WorkerProcess {
    private static final System.Logger LOGGER =
            System.getLogger(LocalWorkerProcess.class.getName());
    private static final long CLOSE_WAIT_SECONDS = 5;
    private static final int DELETE_ATTEMPTS = 20;
    private static final long DELETE_RETRY_MILLIS = 25;

    private final Process process;
    private final Path workingDirectory;
    private boolean cleaned;

    LocalWorkerProcess(Process process, Path workingDirectory) {
        this.process = Objects.requireNonNull(process, "process");
        this.workingDirectory = Objects.requireNonNull(workingDirectory, "workingDirectory");
        process.onExit().thenRun(this::cleanupQuietly);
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
        boolean alive = process.isAlive();
        if (!alive) {
            cleanupQuietly();
        }
        return alive;
    }

    @Override
    public boolean waitFor(Duration timeout) throws InterruptedException {
        Objects.requireNonNull(timeout, "timeout");
        if (timeout.isNegative()) {
            throw new IllegalArgumentException("timeout must not be negative");
        }
        boolean exited = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
        if (exited) {
            cleanupQuietly();
        }
        return exited;
    }

    @Override
    public void destroy() {
        process.destroy();
        if (!process.isAlive()) {
            cleanupQuietly();
        }
    }

    @Override
    public void destroyForcibly() {
        process.destroyForcibly();
        if (!process.isAlive()) {
            cleanupQuietly();
        }
    }

    @Override
    public void close() {
        try {
            if (process.isAlive()) {
                process.destroy();
                if (!process.waitFor(CLOSE_WAIT_SECONDS, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                    process.waitFor(CLOSE_WAIT_SECONDS, TimeUnit.SECONDS);
                }
            }
        } catch (InterruptedException failure) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
        } finally {
            if (!process.isAlive()) {
                cleanupQuietly();
            }
        }
    }

    private void cleanupQuietly() {
        try {
            cleanup();
        } catch (IOException | RuntimeException failure) {
            LOGGER.log(System.Logger.Level.WARNING,
                    "Failed to clean worker working directory");
        }
    }

    private synchronized void cleanup() throws IOException {
        if (!cleaned) {
            deleteDirectory(workingDirectory);
            cleaned = true;
        }
    }

    static void deleteDirectory(Path directory) throws IOException {
        FileSystemException lastFailure = null;
        for (int attempt = 0; attempt < DELETE_ATTEMPTS; attempt++) {
            try {
                deleteDirectoryOnce(directory);
                return;
            } catch (FileSystemException failure) {
                lastFailure = failure;
                if (attempt + 1 < DELETE_ATTEMPTS) {
                    pauseBeforeDeleteRetry(failure);
                }
            }
        }
        throw lastFailure;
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

    private static void pauseBeforeDeleteRetry(IOException failure) throws IOException {
        try {
            Thread.sleep(DELETE_RETRY_MILLIS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            failure.addSuppressed(interrupted);
            throw failure;
        }
    }
}
