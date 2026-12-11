/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host.process;

import com.yicore.script.host.config.ProcessLaunchConfig;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public final class ProcessCommandFactory {
    private static final Set<String> LANGUAGES = Set.of("groovy", "js");
    private static final List<String> APPROVED_ENVIRONMENT =
            List.of("SystemRoot", "LANG", "LC_ALL", "TZ");

    private final ProcessLaunchConfig config;

    public ProcessCommandFactory(ProcessLaunchConfig config) {
        this.config = Objects.requireNonNull(config, "config");
    }

    public ProcessCommand create(String language, Path workingDirectory) throws IOException {
        if (!LANGUAGES.contains(language)) {
            throw new IllegalArgumentException("unsupported worker language");
        }
        Path root = config.tempRoot().toRealPath();
        Path directory = Objects.requireNonNull(workingDirectory, "workingDirectory").toRealPath();
        if (!directory.startsWith(root)) {
            throw new IllegalArgumentException("workingDirectory must be inside tempRoot");
        }

        List<String> arguments = "js".equals(language)
                ? List.of(
                        config.javaExecutable().toString(),
                        "-Xmx" + config.maxHeapMb() + "m",
                        "-XX:+UnlockExperimentalVMOptions",
                        "-XX:+EnableJVMCI",
                        "-jar",
                        config.workerJar().toString(),
                        "--language=" + language)
                : List.of(
                        config.javaExecutable().toString(),
                        "-Xmx" + config.maxHeapMb() + "m",
                        "-jar",
                        config.workerJar().toString(),
                        "--language=" + language);
        return new ProcessCommand(arguments, allowedEnvironment(), directory);
    }

    private Map<String, String> allowedEnvironment() {
        Map<String, String> environment = new LinkedHashMap<>();
        // Windows 子 JVM（winsock/JNI 初始化）依赖 SystemRoot，缺它会出现握手偶发
        // 失败且报错不指向缺环境变量；该变量是 OS 必需值而非秘密，Windows 上无条件
        // 放行（APPROVED_ENVIRONMENT 的其余变量仍要求调用方白名单显式包含）。
        boolean windows = System.getProperty("os.name", "")
                .toLowerCase(java.util.Locale.ROOT).contains("windows");
        for (String name : APPROVED_ENVIRONMENT) {
            boolean approved = config.environmentAllowlist().contains(name)
                    || (windows && "SystemRoot".equals(name));
            if (approved) {
                String value = System.getenv(name);
                if (value != null) {
                    environment.put(name, value);
                }
            }
        }
        return environment;
    }
}
