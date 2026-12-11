/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host.process;

import com.yicore.script.api.launch.WorkerLaunchSpec;
import com.yicore.script.api.launch.WorkerLauncher;
import com.yicore.script.api.launch.WorkerProcess;
import com.yicore.script.host.config.ProcessLaunchConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

public final class ProcessWorkerLauncher implements WorkerLauncher {
    private static final Logger LOG = LoggerFactory.getLogger(ProcessWorkerLauncher.class);
    /** 年龄只筛选清扫候选；删除前仍须确认标记对应的原 worker 已退出。 */
    private static final long ORPHAN_DIR_AGE_MS = Duration.ofHours(1).toMillis();
    private static final String OWNER_FILE = ".worker-owner";

    private final ProcessLaunchConfig config;
    private final ProcessCommandFactory commandFactory;

    public ProcessWorkerLauncher(ProcessLaunchConfig config) {
        this.config = Objects.requireNonNull(config, "config");
        this.commandFactory = new ProcessCommandFactory(config);
        sweepOrphanWorkingDirectories(config.tempRoot());
    }

    /**
     * 清理异常退出遗留的目录，用 PID 和启动时间确认原 worker 已退出。
     * 缺少完整标记或无法读取进程身份时保留目录，避免误删运行中的 worker 文件。
     */
    private static void sweepOrphanWorkingDirectories(Path tempRoot) {
        if (!Files.isDirectory(tempRoot)) {
            return;
        }
        long staleBeforeMs = System.currentTimeMillis() - ORPHAN_DIR_AGE_MS;
        try (var entries = Files.list(tempRoot)) {
            entries.filter(entry -> Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS))
                    .filter(entry -> entry.getFileName().toString().startsWith("worker-"))
                    .forEach(entry -> {
                        try {
                            if (Files.getLastModifiedTime(entry).toMillis() < staleBeforeMs
                                    && ownerHasExited(entry)) {
                                LocalWorkerProcess.deleteDirectory(entry);
                                LOG.info("Swept orphan worker working directory {}", entry);
                            }
                        } catch (IOException | RuntimeException cleanupFailure) {
                            LOG.warn("Failed to sweep orphan worker directory {}: {}",
                                    entry, cleanupFailure.toString());
                        }
                    });
        } catch (IOException listingFailure) {
            LOG.warn("Unable to list worker temp root {} for orphan sweep: {}",
                    tempRoot, listingFailure.toString());
        }
    }

    private static boolean ownerHasExited(Path directory) throws IOException {
        Path marker = directory.resolve(OWNER_FILE);
        if (!Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        // 标记只有 PID 和 ISO 时间；损坏或过大的标记不能成为删除依据。
        byte[] bytes;
        try (var input = Files.newInputStream(marker)) {
            bytes = input.readNBytes(128);
        }
        var lines = new String(bytes, StandardCharsets.UTF_8).lines().toList();
        if (bytes.length == 128 || lines.size() != 2) {
            return false;
        }
        long pid = Long.parseLong(lines.get(0));
        Instant startedAt = Instant.parse(lines.get(1));
        if (pid <= 0) {
            return false;
        }
        var owner = ProcessHandle.of(pid);
        if (owner.isEmpty() || !owner.get().isAlive()) {
            return true;
        }
        return owner.get().info().startInstant()
                .map(currentStart -> !currentStart.equals(startedAt))
                .orElse(false);
    }

    private static void recordOwner(Process process, Path directory) {
        try {
            var startedAt = process.info().startInstant();
            if (startedAt.isPresent()) {
                Files.writeString(directory.resolve(OWNER_FILE),
                        process.pid() + "\n" + startedAt.get(), StandardCharsets.UTF_8);
            }
        } catch (IOException | RuntimeException failure) {
            // 正常退出仍由 LocalWorkerProcess 清理；缺少标记时崩溃清扫必须保留目录。
            LOG.warn("Unable to record worker directory owner {}: {}", directory, failure.toString());
        }
    }

    @Override
    public WorkerProcess launch(WorkerLaunchSpec spec) throws IOException {
        Objects.requireNonNull(spec, "spec");
        Path workingDirectory = Files.createTempDirectory(config.tempRoot(), "worker-");
        try {
            ProcessCommand command = commandFactory.create(spec.language(), workingDirectory);
            ProcessBuilder builder = new ProcessBuilder(command.arguments());
            builder.directory(command.workingDirectory().toFile());
            builder.environment().clear();
            builder.environment().putAll(command.environment());
            Process process = builder.start();
            recordOwner(process, workingDirectory);
            return new LocalWorkerProcess(process, workingDirectory);
        } catch (IOException failure) {
            cleanupAfterFailure(workingDirectory, failure);
            throw failure;
        } catch (RuntimeException failure) {
            cleanupAfterFailure(workingDirectory, failure);
            throw failure;
        }
    }

    private static void cleanupAfterFailure(Path workingDirectory, Exception failure) {
        try {
            LocalWorkerProcess.deleteDirectory(workingDirectory);
        } catch (IOException cleanupFailure) {
            failure.addSuppressed(cleanupFailure);
        }
    }
}
