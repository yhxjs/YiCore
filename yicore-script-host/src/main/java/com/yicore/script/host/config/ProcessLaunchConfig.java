/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host.config;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Set;

public record ProcessLaunchConfig(
        Path javaExecutable,
        Path workerJar,
        Path tempRoot,
        int maxHeapMb,
        Set<String> environmentAllowlist
) {
    public ProcessLaunchConfig {
        javaExecutable = normalize(javaExecutable, "javaExecutable");
        workerJar = normalize(workerJar, "workerJar");
        tempRoot = normalize(tempRoot, "tempRoot");
        if (!Files.isRegularFile(javaExecutable)) {
            throw new IllegalArgumentException("javaExecutable must be a regular file");
        }
        if (!Files.isRegularFile(workerJar)) {
            throw new IllegalArgumentException("workerJar must be a regular file");
        }
        if (!Files.isDirectory(tempRoot)) {
            throw new IllegalArgumentException("tempRoot must be a directory");
        }
        if (maxHeapMb <= 0) {
            throw new IllegalArgumentException("maxHeapMb must be greater than zero");
        }
        environmentAllowlist = Set.copyOf(
                Objects.requireNonNull(environmentAllowlist, "environmentAllowlist"));
        if (environmentAllowlist.stream().anyMatch(String::isBlank)) {
            throw new IllegalArgumentException("environmentAllowlist must not contain blank names");
        }
    }

    private static Path normalize(Path path, String name) {
        return Objects.requireNonNull(path, name).toAbsolutePath().normalize();
    }
}
