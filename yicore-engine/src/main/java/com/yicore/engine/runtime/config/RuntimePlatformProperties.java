/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.config;

import com.yicore.script.host.config.ContainerLaunchConfig;
import com.yicore.script.host.config.ProcessLaunchConfig;
import com.yicore.script.host.config.ScriptHostConfig;
import com.yicore.script.host.config.WorkerMode;
import com.yicore.script.host.config.WorkerPoolConfig;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;
import java.util.Set;

@ConfigurationProperties(prefix = "yicore.runtime")
public class RuntimePlatformProperties {
    private boolean enabled = true;
    private String workerMode = "PROCESS";
    private Path workerJavaExecutable = defaultJavaExecutable();
    private Path workerJar = Path.of("yicore-script-worker", "target",
            "yicore-script-worker.jar");
    private Path workerTempRoot = Path.of(System.getProperty("java.io.tmpdir"),
            "yicore-script-workers");
    private int workerMaxHeapMb = 128;
    private Set<String> workerEnvironmentAllowlist = Set.of();
    private String containerImage = "yicore-script-worker:latest";
    private long containerMemoryBytes = 256L * 1024 * 1024;
    private double containerCpuLimit = 1.0d;
    private int containerPidsLimit = 64;
    private long containerTmpfsBytes = 16L * 1024 * 1024;
    private final WorkerPool workerPool = new WorkerPool();

    /**
     * Worker 进程池参数（默认值取自 {@link WorkerPoolConfig#defaults()}）。
     * 暴露为 {@code yicore.runtime.worker-pool.*} 配置；池上限需与执行并发
     * （yicore.execution 异步线程池）匹配，避免脚本节点排队 queueTimeout。
     */
    @lombok.Data
    public static class WorkerPool {
        private int minIdlePerLanguage;
        private int maxWorkersPerLanguage;
        private int maxQueueSizePerLanguage;
        private long queueTimeoutMs;
        private long workerStartupTimeoutMs;
        private int workerMaxExecutions;
        private long workerMaxLifetimeMs;
        private long workerIdleTimeoutMs;
        private long workerKillWaitMs;
        private long shutdownGraceMs;
        private long maxScriptBytes;
        private long maxInputBytes;
        private long maxOutputBytes;
        private int maxProtocolLineBytes;
        private int maxStderrBytesPerRequest;
        private long maxExecutionTimeoutMs;

        public WorkerPool() {
            WorkerPoolConfig d = WorkerPoolConfig.defaults();
            this.minIdlePerLanguage = d.minIdlePerLanguage();
            this.maxWorkersPerLanguage = d.maxWorkersPerLanguage();
            this.maxQueueSizePerLanguage = d.maxQueueSizePerLanguage();
            this.queueTimeoutMs = d.queueTimeoutMs();
            this.workerStartupTimeoutMs = d.workerStartupTimeoutMs();
            this.workerMaxExecutions = d.workerMaxExecutions();
            this.workerMaxLifetimeMs = d.workerMaxLifetimeMs();
            this.workerIdleTimeoutMs = d.workerIdleTimeoutMs();
            this.workerKillWaitMs = d.workerKillWaitMs();
            this.shutdownGraceMs = d.shutdownGraceMs();
            this.maxScriptBytes = d.maxScriptBytes();
            this.maxInputBytes = d.maxInputBytes();
            this.maxOutputBytes = d.maxOutputBytes();
            this.maxProtocolLineBytes = d.maxProtocolLineBytes();
            this.maxStderrBytesPerRequest = d.maxStderrBytesPerRequest();
            this.maxExecutionTimeoutMs = d.maxExecutionTimeoutMs();
        }
    }

    public WorkerPool getWorkerPool() {
        return workerPool;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getWorkerMode() {
        return workerMode;
    }

    public void setWorkerMode(String workerMode) {
        if (workerMode == null || workerMode.isBlank()) {
            throw new IllegalArgumentException("workerMode must not be blank");
        }
        String normalized = workerMode.trim().toUpperCase(java.util.Locale.ROOT);
        if (!java.util.Set.of("PROCESS", "CONTAINER").contains(normalized)) {
            throw new IllegalArgumentException("workerMode must be PROCESS or CONTAINER");
        }
        this.workerMode = normalized;
    }

    public Path getWorkerJavaExecutable() {
        return workerJavaExecutable;
    }

    public void setWorkerJavaExecutable(Path workerJavaExecutable) {
        this.workerJavaExecutable = requirePath(workerJavaExecutable, "workerJavaExecutable");
    }

    public Path getWorkerJar() {
        return workerJar;
    }

    public void setWorkerJar(Path workerJar) {
        this.workerJar = requirePath(workerJar, "workerJar");
    }

    public Path getWorkerTempRoot() {
        return workerTempRoot;
    }

    public void setWorkerTempRoot(Path workerTempRoot) {
        this.workerTempRoot = requirePath(workerTempRoot, "workerTempRoot");
    }

    public int getWorkerMaxHeapMb() {
        return workerMaxHeapMb;
    }

    public void setWorkerMaxHeapMb(int workerMaxHeapMb) {
        this.workerMaxHeapMb = workerMaxHeapMb;
    }

    public Set<String> getWorkerEnvironmentAllowlist() {
        return workerEnvironmentAllowlist;
    }

    public void setWorkerEnvironmentAllowlist(Set<String> workerEnvironmentAllowlist) {
        this.workerEnvironmentAllowlist = Set.copyOf(
                workerEnvironmentAllowlist == null ? Set.of() : workerEnvironmentAllowlist);
    }

    public String getContainerImage() {
        return containerImage;
    }

    public void setContainerImage(String containerImage) {
        this.containerImage = containerImage;
    }

    public long getContainerMemoryBytes() {
        return containerMemoryBytes;
    }

    public void setContainerMemoryBytes(long containerMemoryBytes) {
        this.containerMemoryBytes = containerMemoryBytes;
    }

    public double getContainerCpuLimit() {
        return containerCpuLimit;
    }

    public void setContainerCpuLimit(double containerCpuLimit) {
        this.containerCpuLimit = containerCpuLimit;
    }

    public int getContainerPidsLimit() {
        return containerPidsLimit;
    }

    public void setContainerPidsLimit(int containerPidsLimit) {
        this.containerPidsLimit = containerPidsLimit;
    }

    public long getContainerTmpfsBytes() {
        return containerTmpfsBytes;
    }

    public void setContainerTmpfsBytes(long containerTmpfsBytes) {
        this.containerTmpfsBytes = containerTmpfsBytes;
    }

    public ScriptHostConfig toScriptHostConfig() {
        WorkerMode mode = WorkerMode.valueOf(workerMode);
        ProcessLaunchConfig process = null;
        ContainerLaunchConfig container = null;
        if (mode == WorkerMode.PROCESS) {
            process = new ProcessLaunchConfig(
                    workerJavaExecutable,
                    workerJar,
                    workerTempRoot,
                    workerMaxHeapMb,
                    workerEnvironmentAllowlist);
        } else {
            container = new ContainerLaunchConfig(
                    containerImage,
                    true,
                    true,
                    true,
                    true,
                    containerMemoryBytes,
                    containerCpuLimit,
                    containerPidsLimit,
                    containerTmpfsBytes);
        }
        WorkerPool p = workerPool;
        WorkerPoolConfig pool = new WorkerPoolConfig(
                p.getMinIdlePerLanguage(),
                p.getMaxWorkersPerLanguage(),
                p.getMaxQueueSizePerLanguage(),
                p.getQueueTimeoutMs(),
                p.getWorkerStartupTimeoutMs(),
                p.getWorkerMaxExecutions(),
                p.getWorkerMaxLifetimeMs(),
                p.getWorkerIdleTimeoutMs(),
                p.getWorkerKillWaitMs(),
                p.getShutdownGraceMs(),
                p.getMaxScriptBytes(),
                p.getMaxInputBytes(),
                p.getMaxOutputBytes(),
                p.getMaxProtocolLineBytes(),
                p.getMaxStderrBytesPerRequest(),
                p.getMaxExecutionTimeoutMs());
        return new ScriptHostConfig(mode, pool, process, container);
    }

    private static Path requirePath(Path value, String name) {
        if (value == null) {
            throw new IllegalArgumentException(name + " must not be null");
        }
        return value;
    }

    private static Path defaultJavaExecutable() {
        String executable = System.getProperty("os.name", "")
                .toLowerCase(java.util.Locale.ROOT).contains("win") ? "java.exe" : "java";
        return Path.of(System.getProperty("java.home"), "bin", executable);
    }
}
