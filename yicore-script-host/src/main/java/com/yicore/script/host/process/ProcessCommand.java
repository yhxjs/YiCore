/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host.process;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public record ProcessCommand(
        List<String> arguments,
        Map<String, String> environment,
        Path workingDirectory
) {
    public ProcessCommand {
        arguments = List.copyOf(Objects.requireNonNull(arguments, "arguments"));
        environment = Map.copyOf(Objects.requireNonNull(environment, "environment"));
        workingDirectory = Objects.requireNonNull(workingDirectory, "workingDirectory")
                .toAbsolutePath()
                .normalize();
        if (arguments.isEmpty()) {
            throw new IllegalArgumentException("arguments must not be empty");
        }
        if (!Files.isDirectory(workingDirectory)) {
            throw new IllegalArgumentException("workingDirectory must be a directory");
        }
    }
}
