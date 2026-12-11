/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host;

import com.yicore.script.api.protocol.ResultMessage;
import com.yicore.script.host.config.ContainerLaunchConfig;
import com.yicore.script.host.config.ScriptHostConfig;
import com.yicore.script.host.config.WorkerMode;
import com.yicore.script.host.config.WorkerPoolConfig;
import com.yicore.script.host.source.ScriptSourceResolver;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ScriptHostFactoryTest {
    @Test
    void containerModeNeverFallsBackToProcess() {
        ScriptHostFactory factory = new ScriptHostFactory();

        assertThrows(
                IllegalStateException.class,
                () -> factory.create(containerConfig(), emptyResolver(), Optional.empty())
        );
    }

    @Test
    void containerModeUsesTheExplicitLauncherForBothLanguagePools() {
        ScriptHostFactory factory = new ScriptHostFactory();
        ResponsiveLauncher launcher = new ResponsiveLauncher(
                (requestId, executionId) -> ResultMessage.success(
                        requestId, executionId, Map.of()));

        try (ScriptHostExecutor ignored = factory.create(
                containerConfig(),
                emptyResolver(),
                Optional.of(launcher))) {
            assertEquals(2, launcher.launchCount());
        }
    }

    private static ScriptHostConfig containerConfig() {
        ContainerLaunchConfig container = new ContainerLaunchConfig(
                "registry.example/yicore-worker:1",
                true,
                true,
                true,
                true,
                134_217_728,
                1.0,
                64,
                67_108_864
        );
        return new ScriptHostConfig(
                WorkerMode.CONTAINER,
                WorkerPoolConfig.defaults(),
                null,
                container
        );
    }

    private static ScriptSourceResolver emptyResolver() {
        return (code, version) -> Optional.empty();
    }
}
