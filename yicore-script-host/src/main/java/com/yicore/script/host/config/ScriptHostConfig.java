/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host.config;

import java.util.Objects;

public record ScriptHostConfig(
        WorkerMode mode,
        WorkerPoolConfig pool,
        ProcessLaunchConfig process,
        ContainerLaunchConfig container
) {
    public ScriptHostConfig {
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(pool, "pool");
        if (mode == WorkerMode.PROCESS && process == null) {
            throw new IllegalArgumentException("PROCESS mode requires process configuration");
        }
        if (mode == WorkerMode.CONTAINER && container == null) {
            throw new IllegalArgumentException("CONTAINER mode requires container configuration");
        }
    }
}
