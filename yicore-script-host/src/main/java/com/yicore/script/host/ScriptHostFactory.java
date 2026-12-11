/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host;

import com.yicore.script.api.launch.WorkerLauncher;
import com.yicore.script.host.config.ScriptHostConfig;
import com.yicore.script.host.config.WorkerMode;
import com.yicore.script.host.pool.WorkerPoolManager;
import com.yicore.script.host.process.ProcessWorkerLauncher;
import com.yicore.script.host.source.ScriptSourceResolver;
import com.yicore.script.host.transport.WorkerClientFactory;

import java.util.Objects;
import java.util.Optional;

public final class ScriptHostFactory {
    public ScriptHostExecutor create(
            ScriptHostConfig config,
            ScriptSourceResolver resolver,
            Optional<WorkerLauncher> containerLauncher
    ) {
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(resolver, "resolver");
        Objects.requireNonNull(containerLauncher, "containerLauncher");

        WorkerLauncher launcher = switch (config.mode()) {
            case PROCESS -> new ProcessWorkerLauncher(config.process());
            case CONTAINER -> containerLauncher.orElseThrow(
                    () -> new IllegalStateException(
                            "CONTAINER mode requires a WorkerLauncher implementation"));
        };
        WorkerClientFactory clients = new WorkerClientFactory(launcher, config.pool());
        WorkerPoolManager pools = new WorkerPoolManager(config.pool(), clients);
        return new ScriptHostExecutor(config.pool(), resolver, pools);
    }
}
