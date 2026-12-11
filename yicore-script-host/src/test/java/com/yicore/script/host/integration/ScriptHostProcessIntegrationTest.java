/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host.integration;

import com.yicore.runtime.script.ScriptExecutionRequest;
import com.yicore.runtime.script.ScriptExecutionResult;
import com.yicore.runtime.script.ScriptValidationRequest;
import com.yicore.runtime.script.ScriptValidationResult;
import com.yicore.script.api.launch.WorkerLaunchSpec;
import com.yicore.script.api.protocol.ScriptProtocolErrorCodes;
import com.yicore.script.host.ScriptHostExecutor;
import com.yicore.script.host.ScriptHostFactory;
import com.yicore.script.host.config.ContainerLaunchConfig;
import com.yicore.script.host.config.ScriptHostConfig;
import com.yicore.script.host.config.WorkerMode;
import com.yicore.script.host.config.WorkerPoolConfig;
import com.yicore.script.host.source.ResolvedScript;
import com.yicore.script.host.source.ScriptSourceResolver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScriptHostProcessIntegrationTest {
    private static final long MAX_OUTPUT_BYTES = 1_048_576;

    @TempDir
    Path tempRoot;

    @Test
    void validatesRealGroovyAndJavaScriptWithoutExecutingTheirBodies() {
        ClasspathWorkerLauncher launcher = new ClasspathWorkerLauncher(tempRoot);
        try (ScriptHostExecutor host = createHost(
                WorkerPoolConfig.defaults(), Map.of(), launcher)) {
            ScriptValidationResult groovy = host.validate(new ScriptValidationRequest(
                    "request-groovy-validate",
                    "groovy",
                    "groovy-draft",
                    "3",
                    "1.intdiv(0)"
            ));
            ScriptValidationResult javascript = host.validate(new ScriptValidationRequest(
                    "request-js-validate",
                    "js",
                    "js-draft",
                    "3",
                    "throw new Error('must not run');"
            ));

            assertTrue(groovy.success());
            assertNull(groovy.error());
            assertTrue(javascript.success());
            assertNull(javascript.error());
        }
        assertEquals(0, launcher.alivePids().size());
    }

    @Test
    void executesNestedJsonInRealGroovyAndJavaScriptWorkers() {
        Map<String, ResolvedScript> scripts = Map.of(
                "groovy-sum", script("groovy-sum", "groovy",
                        "return [total: input.left + input.right, nested: [name: input.name]]"),
                "js-sum", script("js-sum", "js",
                        "return { total: input.left + input.right, nested: { name: input.name } };"),
                "groovy-final", script("groovy-final", "groovy", "[value: input.value]"),
                "js-no-return", script("js-no-return", "js", "const value = input.value;")
        );
        ClasspathWorkerLauncher launcher = new ClasspathWorkerLauncher(tempRoot);
        try (ScriptHostExecutor host = createHost(WorkerPoolConfig.defaults(), scripts, launcher)) {
            Map<String, Object> input = Map.of("left", 3, "right", 4, "name", "YiCore");

            ScriptExecutionResult groovy = host.execute(
                    request("groovy-sum", "groovy", input, MAX_OUTPUT_BYTES, 2_000));
            ScriptExecutionResult js = host.execute(
                    request("js-sum", "js", input, MAX_OUTPUT_BYTES, 2_000));
            ScriptExecutionResult finalExpression = host.execute(
                    request("groovy-final", "groovy", Map.of("value", 9), MAX_OUTPUT_BYTES, 2_000));
            ScriptExecutionResult noReturn = host.execute(
                    request("js-no-return", "js", Map.of("value", 9), MAX_OUTPUT_BYTES, 2_000));

            assertTrue(groovy.success());
            assertEquals(Map.of("total", 7, "nested", Map.of("name", "YiCore")), groovy.output());
            assertTrue(js.success());
            assertEquals(Map.of("total", 7, "nested", Map.of("name", "YiCore")), js.output());
            assertEquals(Map.of("value", 9), finalExpression.output());
            assertTrue(noReturn.success());
            assertNull(noReturn.output());
        }
        assertEquals(0, launcher.alivePids().size());
    }

    @Test
    void isolatesStateAcrossConsecutiveRequestsOnTheSameWorkers() {
        Map<String, ResolvedScript> scripts = Map.of(
                "groovy-write", script("groovy-write", "groovy",
                        "leaked = input.value; return leaked"),
                "groovy-read", script("groovy-read", "groovy", "return leaked"),
                "js-write", script("js-write", "js", "globalThis.leaked = input.value;"),
                "js-read", script("js-read", "js", "return globalThis.leaked;")
        );
        ClasspathWorkerLauncher launcher = new ClasspathWorkerLauncher(tempRoot);
        try (ScriptHostExecutor host = createHost(singleWorkerPool(), scripts, launcher)) {
            long groovyPid = launcher.onlyAlivePid("groovy");
            long jsPid = launcher.onlyAlivePid("js");

            ScriptExecutionResult groovyWrite = host.execute(
                    request("groovy-write", "groovy", Map.of("value", "first"),
                            MAX_OUTPUT_BYTES, 2_000));
            ScriptExecutionResult groovyRead = host.execute(
                    request("groovy-read", "groovy", Map.of(), MAX_OUTPUT_BYTES, 2_000));
            ScriptExecutionResult jsWrite = host.execute(
                    request("js-write", "js", Map.of("value", "first"), MAX_OUTPUT_BYTES, 2_000));
            ScriptExecutionResult jsRead = host.execute(
                    request("js-read", "js", Map.of(), MAX_OUTPUT_BYTES, 2_000));

            assertFailure(groovyWrite, ScriptProtocolErrorCodes.RUNTIME);
            assertFailure(groovyRead, ScriptProtocolErrorCodes.RUNTIME);
            assertTrue(jsWrite.success());
            assertNull(jsWrite.output());
            assertTrue(jsRead.success());
            assertNull(jsRead.output());
            assertEquals(groovyPid, launcher.onlyAlivePid("groovy"));
            assertEquals(jsPid, launcher.onlyAlivePid("js"));
        }
        assertEquals(0, launcher.alivePids().size());
    }

    @Test
    void returnsCompileRuntimeAndOutputLimitErrorsAndKeepsHealthyWorkersReusable() {
        Map<String, ResolvedScript> scripts = Map.of(
                "compile", script("compile", "groovy", "return ["),
                "runtime", script("runtime", "groovy", "1.intdiv(0)"),
                "output", script("output", "groovy", "return input.value"),
                "recover", script("recover", "groovy", "return [ok: true]")
        );
        ClasspathWorkerLauncher launcher = new ClasspathWorkerLauncher(tempRoot);
        try (ScriptHostExecutor host = createHost(singleWorkerPool(), scripts, launcher)) {
            long oldPid = launcher.onlyAlivePid("groovy");

            assertFailure(host.execute(request(
                    "compile", "groovy", Map.of(), MAX_OUTPUT_BYTES, 2_000)),
                    ScriptProtocolErrorCodes.COMPILE);
            assertFailure(host.execute(request(
                    "runtime", "groovy", Map.of(), MAX_OUTPUT_BYTES, 2_000)),
                    ScriptProtocolErrorCodes.RUNTIME);
            assertFailure(host.execute(request(
                    "output", "groovy", Map.of("value", "x".repeat(4_096)), 64, 2_000)),
                    ScriptProtocolErrorCodes.OUTPUT_LIMIT);

            ScriptExecutionResult recovered = host.execute(
                    request("recover", "groovy", Map.of(), MAX_OUTPUT_BYTES, 2_000));
            assertTrue(recovered.success());
            assertEquals(Map.of("ok", true), recovered.output());
            assertEquals(oldPid, launcher.onlyAlivePid("groovy"));
        }
        assertEquals(0, launcher.alivePids().size());
    }

    @Test
    void killsTimedOutWorkerBeforeReturningAndRecoversWithANewPid() {
        Map<String, ResolvedScript> scripts = Map.of(
                "infinite", script("infinite", "js", "while (true) {}"),
                "recover", script("recover", "js", "return { ok: true };")
        );
        ClasspathWorkerLauncher launcher = new ClasspathWorkerLauncher(tempRoot);
        try (ScriptHostExecutor host = createHost(singleWorkerPool(), scripts, launcher)) {
            // 先通过协议完成语言初始化，200ms 预算只覆盖无限脚本的执行。
            assertTrue(host.validate(new ScriptValidationRequest(
                    "warm-timeout-worker", "js", "infinite", "1", scripts.get("infinite").script())).success());
            long oldPid = launcher.onlyAlivePid("js");

            ScriptExecutionResult timeout = host.execute(
                    request("infinite", "js", Map.of(), MAX_OUTPUT_BYTES, 200));

            assertFailure(timeout, ScriptProtocolErrorCodes.TIMEOUT);
            assertFalse(launcher.isAlive(oldPid));
            // 新进程的首次 Graal 初始化使用现有启动预算，恢复执行仍保留原 2s 限制。
            ScriptValidationResult initialized = host.validate(new ScriptValidationRequest(
                    "warm-recovery-worker", "js", "recover", "1", scripts.get("recover").script()));
            assertTrue(initialized.success(), () -> "Recovery initialization failed: " + initialized.error());
            long initializedPid = launcher.onlyAlivePid("js");
            assertNotEquals(oldPid, initializedPid);
            ScriptExecutionResult recovered = host.execute(
                    request("recover", "js", Map.of(), MAX_OUTPUT_BYTES, 2_000));
            assertTrue(recovered.success(), () -> "Recovery failed: " + recovered.error());
            long newPid = launcher.onlyAlivePid("js");
            assertNotEquals(oldPid, newPid);
            assertEquals(initializedPid, newPid);
        }
        assertEquals(0, launcher.alivePids().size());
    }

    @Test
    void mapsWorkerExitAndRecoversWithANewPid() {
        Map<String, ResolvedScript> scripts = Map.of(
                "exit", script("exit", "groovy", "while (true) {}"),
                "recover", script("recover", "groovy", "return [ok: true]")
        );
        ClasspathWorkerLauncher launcher = new ClasspathWorkerLauncher(tempRoot);
        launcher.exitNextWorkerOnExecute("groovy");
        try (ScriptHostExecutor host = createHost(singleWorkerPool(), scripts, launcher)) {
            long oldPid = launcher.onlyAlivePid("groovy");

            ScriptExecutionResult exit = host.execute(
                    request("exit", "groovy", Map.of(), MAX_OUTPUT_BYTES, 2_000));

            assertFailure(exit, ScriptProtocolErrorCodes.WORKER_EXIT);
            assertFalse(launcher.isAlive(oldPid));
            ScriptExecutionResult recovered = host.execute(
                    request("recover", "groovy", Map.of(), MAX_OUTPUT_BYTES, 2_000));
            long newPid = launcher.onlyAlivePid("groovy");
            assertTrue(recovered.success());
            assertNotEquals(oldPid, newPid);
        }
        assertEquals(0, launcher.alivePids().size());
    }

    @Test
    void rejectsProtocolPollutionKillsWorkerAndRecoversWithANewPid() {
        Map<String, ResolvedScript> scripts = Map.of(
                "pollute", script("pollute", "groovy", "return true"),
                "recover", script("recover", "groovy", "return [ok: true]")
        );
        ClasspathWorkerLauncher launcher = new ClasspathWorkerLauncher(tempRoot);
        launcher.polluteNextWorkerResponse("groovy");
        try (ScriptHostExecutor host = createHost(singleWorkerPool(), scripts, launcher)) {
            long oldPid = launcher.onlyAlivePid("groovy");

            ScriptExecutionResult protocol = host.execute(
                    request("pollute", "groovy", Map.of(), MAX_OUTPUT_BYTES, 2_000));

            assertFailure(protocol, ScriptProtocolErrorCodes.PROTOCOL);
            assertFalse(launcher.isAlive(oldPid));
            ScriptExecutionResult recovered = host.execute(
                    request("recover", "groovy", Map.of(), MAX_OUTPUT_BYTES, 2_000));
            long newPid = launcher.onlyAlivePid("groovy");
            assertTrue(recovered.success());
            assertNotEquals(oldPid, newPid);
        }
        assertEquals(0, launcher.alivePids().size());
    }

    @Test
    void keepsLanguagePoolsIndependentWhileGroovyWorkerIsBusy() throws Exception {
        Map<String, ResolvedScript> scripts = Map.of(
                "groovy-infinite", script("groovy-infinite", "groovy", "while (true) {}"),
                "js-fast", script("js-fast", "js", "return { ok: true };")
        );
        ClasspathWorkerLauncher launcher = new ClasspathWorkerLauncher(tempRoot);
        try (ScriptHostExecutor host = createHost(singleWorkerPool(), scripts, launcher);
             ExecutorService executor = Executors.newSingleThreadExecutor()) {
            // Complete one-time JS compilation before checking pool independence.
            assertTrue(host.execute(request(
                    "js-fast", "js", Map.of(), MAX_OUTPUT_BYTES, 10_000)).success());
            long groovyPid = launcher.onlyAlivePid("groovy");
            Future<ScriptExecutionResult> slow = executor.submit(() -> host.execute(
                    request("groovy-infinite", "groovy", Map.of(), MAX_OUTPUT_BYTES, 3_000)));
            assertTrue(launcher.awaitExecutionCount(groovyPid, 1, Duration.ofSeconds(2)));

            ScriptExecutionResult fast = host.execute(
                    request("js-fast", "js", Map.of(), MAX_OUTPUT_BYTES, 1_000));

            assertTrue(fast.success());
            assertEquals(Map.of("ok", true), fast.output());
            assertFalse(slow.isDone());
            assertFailure(slow.get(4, TimeUnit.SECONDS), ScriptProtocolErrorCodes.TIMEOUT);
        }
        assertEquals(0, launcher.alivePids().size());
    }

    @Test
    void failedLaunchAfterProcessStartKillsChildAndDeletesWorkingDirectory() throws Exception {
        ClasspathWorkerLauncher launcher = new ClasspathWorkerLauncher(tempRoot);
        launcher.failNextLaunchAfterStart("groovy");
        long pid = -1;
        try {
            assertThrows(IllegalStateException.class,
                    () -> launcher.launch(new WorkerLaunchSpec("failed-worker", "groovy")));
            pid = launcher.lastStartedPid("groovy");

            assertTrue(awaitProcessExit(pid, Duration.ofSeconds(2)));
            assertEquals(0, workerDirectoryCount());
        } finally {
            if (pid > 0) {
                ProcessHandle.of(pid).filter(ProcessHandle::isAlive)
                        .ifPresent(ProcessHandle::destroyForcibly);
            }
        }
    }

    static ScriptHostExecutor createHost(
            WorkerPoolConfig pool,
            Map<String, ResolvedScript> scripts,
            ClasspathWorkerLauncher launcher
    ) {
        ScriptSourceResolver resolver = (code, version) -> Optional.ofNullable(scripts.get(code));
        ScriptHostConfig config = new ScriptHostConfig(
                WorkerMode.CONTAINER,
                pool,
                null,
                new ContainerLaunchConfig(
                        "classpath-worker",
                        true,
                        true,
                        true,
                        true,
                        134_217_728,
                        1.0,
                        64,
                        67_108_864
                )
        );
        return new ScriptHostFactory().create(config, resolver, Optional.of(launcher));
    }

    static ScriptExecutionRequest request(
            String scriptCode,
            String language,
            Map<String, Object> input,
            long maxOutputBytes,
            long timeoutMs
    ) {
        return new ScriptExecutionRequest(
                "request-" + scriptCode,
                "execution-" + scriptCode,
                "node-" + scriptCode,
                language,
                scriptCode,
                "1",
                input,
                timeoutMs,
                maxOutputBytes
        );
    }

    static ResolvedScript script(String code, String language, String source) {
        return new ResolvedScript(code, "1", language, source);
    }

    static WorkerPoolConfig singleWorkerPool() {
        WorkerPoolConfig defaults = WorkerPoolConfig.defaults();
        return new WorkerPoolConfig(
                1,
                1,
                8,
                5_000,
                defaults.workerStartupTimeoutMs(),
                defaults.workerMaxExecutions(),
                defaults.workerMaxLifetimeMs(),
                defaults.workerIdleTimeoutMs(),
                2_000,
                defaults.shutdownGraceMs(),
                defaults.maxScriptBytes(),
                defaults.maxInputBytes(),
                defaults.maxOutputBytes(),
                defaults.maxProtocolLineBytes(),
                defaults.maxStderrBytesPerRequest(),
                defaults.maxExecutionTimeoutMs()
        );
    }

    static void assertFailure(ScriptExecutionResult result, String code) {
        assertFalse(result.success());
        assertNull(result.output());
        assertEquals(code, result.error().code());
    }

    private static boolean awaitProcessExit(long pid, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false)
                && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
        return ProcessHandle.of(pid).map(process -> !process.isAlive()).orElse(true);
    }

    private long workerDirectoryCount() throws Exception {
        try (var paths = Files.list(tempRoot)) {
            return paths.filter(path -> path.getFileName().toString()
                    .startsWith("classpath-worker-")).count();
        }
    }
}
