/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host.integration;

import com.yicore.runtime.budget.CancellationSource;
import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.compile.DefaultRuntimeCompiler;
import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.execute.ExecutionOptions;
import com.yicore.runtime.execute.ExecutionResult;
import com.yicore.runtime.execute.ExecutionStatus;
import com.yicore.runtime.execute.TreeChainRuntime;
import com.yicore.runtime.ir.ChainDefinition;
import com.yicore.runtime.ir.ExecutionLimits;
import com.yicore.runtime.ir.IrDocument;
import com.yicore.runtime.ir.NodeDefinition;
import com.yicore.runtime.ir.NodeType;
import com.yicore.runtime.ir.ResiliencePolicy;
import com.yicore.runtime.ir.ScriptReference;
import com.yicore.runtime.ir.UiMetadata;
import com.yicore.runtime.script.ScriptExecutionResult;
import com.yicore.runtime.trace.TraceSink;
import com.yicore.script.host.ScriptHostExecutor;
import com.yicore.script.host.pool.LanguageWorkerPool;
import com.yicore.script.host.pool.WorkerPoolManager;
import com.yicore.script.host.source.ResolvedScript;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScriptRuntimeIntegrationTest {
    private static final long MAX_OUTPUT_BYTES = 1_048_576;

    @TempDir
    Path tempRoot;

    @Test
    void queueWaitPastChainDeadlineReturnsRuntimeTimeoutAndRemovesWaiter() throws Exception {
        Map<String, ResolvedScript> scripts = queueScripts();
        ClasspathWorkerLauncher launcher = new ClasspathWorkerLauncher(tempRoot);
        try (ScriptHostExecutor host = ScriptHostProcessIntegrationTest.createHost(
                ScriptHostProcessIntegrationTest.singleWorkerPool(), scripts, launcher);
             ExecutorService executor = Executors.newFixedThreadPool(2)) {
            long pid = launcher.onlyAlivePid("js");
            // Keep the worker busy beyond the 2s chain deadline while leaving room for
            // the cold worker's one-time JavaScript compilation before the observation timeout.
            Future<ScriptExecutionResult> holder = occupyJavaScriptWorker(host, executor, 2_500);
            assertTrue(launcher.awaitExecutionCount(pid, 1, Duration.ofSeconds(2)));

            Future<ExecutionResult> queued = executor.submit(() -> executeRuntime(
                    host, "success", "js", 3_000, 2_000,
                    new CancellationSource(), Map.of("value", 7)));
            assertTrue(awaitWaiterCount(host, "js", 1, Duration.ofSeconds(2)));
            ExecutionResult deadline = queued.get(3, TimeUnit.SECONDS);

            assertEquals(ExecutionStatus.TIMED_OUT, deadline.status(),
                    () -> String.valueOf(deadline.error()));
            assertEquals(ErrorCodes.RUNTIME_TIMEOUT, deadline.error().code());
            assertEquals(0, waiterCount(host, "js"));
            assertEquals(1, launcher.executionCount(pid));
            assertTrue(holder.get(4, TimeUnit.SECONDS).success());
            assertTrue(host.execute(ScriptHostProcessIntegrationTest.request(
                    "success", "js", Map.of("value", 8), MAX_OUTPUT_BYTES, 1_000)).success());
            assertEquals(2, launcher.executionCount(pid));
        }
        assertEquals(0, launcher.alivePids().size());
    }

    @Test
    void queueWaitCancellationReturnsRuntimeCancelledAndRemovesWaiter() throws Exception {
        Map<String, ResolvedScript> scripts = queueScripts();
        ClasspathWorkerLauncher launcher = new ClasspathWorkerLauncher(tempRoot);
        try (ScriptHostExecutor host = ScriptHostProcessIntegrationTest.createHost(
                ScriptHostProcessIntegrationTest.singleWorkerPool(), scripts, launcher);
             ExecutorService executor = Executors.newFixedThreadPool(2)) {
            long pid = launcher.onlyAlivePid("js");
            Future<ScriptExecutionResult> holder = occupyJavaScriptWorker(host, executor, 700);
            assertTrue(launcher.awaitExecutionCount(pid, 1, Duration.ofSeconds(2)));
            CancellationSource cancellation = new CancellationSource();
            Future<ExecutionResult> queued = executor.submit(() -> executeRuntime(
                    host, "success", "js", 500, 5_000,
                    cancellation, Map.of("value", 7)));
            assertTrue(awaitWaiterCount(host, "js", 1, Duration.ofSeconds(2)));
            assertFalse(queued.isDone());
            assertEquals(1, launcher.executionCount(pid));

            cancellation.cancel("caller cancelled queued script");
            ExecutionResult cancelled = queued.get(3, TimeUnit.SECONDS);

            assertEquals(ExecutionStatus.CANCELLED, cancelled.status(),
                    () -> String.valueOf(cancelled.error()));
            assertEquals(ErrorCodes.RUNTIME_CANCELLED, cancelled.error().code());
            assertEquals(0, waiterCount(host, "js"));
            assertEquals(1, launcher.executionCount(pid));
            assertTrue(holder.get(2, TimeUnit.SECONDS).success());
            assertTrue(host.execute(ScriptHostProcessIntegrationTest.request(
                    "success", "js", Map.of("value", 8), MAX_OUTPUT_BYTES, 1_000)).success());
            assertEquals(2, launcher.executionCount(pid));
        }
        assertEquals(0, launcher.alivePids().size());
    }

    @Test
    void executionCancellationKillsWorkerBeforeRuntimeReturnsAndReplacementSucceeds()
            throws Exception {
        Map<String, ResolvedScript> scripts = Map.of(
                "infinite", ScriptHostProcessIntegrationTest.script(
                        "infinite", "groovy", "while (true) {}"),
                "success", ScriptHostProcessIntegrationTest.script(
                        "success", "groovy", "return [actual: input.value]")
        );
        ClasspathWorkerLauncher launcher = new ClasspathWorkerLauncher(tempRoot);
        try (ScriptHostExecutor host = ScriptHostProcessIntegrationTest.createHost(
                ScriptHostProcessIntegrationTest.singleWorkerPool(), scripts, launcher);
             ExecutorService executor = Executors.newSingleThreadExecutor()) {
            long oldPid = launcher.onlyAlivePid("groovy");
            CancellationSource cancellation = new CancellationSource();
            Future<ExecutionResult> running = executor.submit(() -> executeRuntime(
                    host, "infinite", "groovy", 5_000, 10_000,
                    cancellation, Map.of()));
            assertTrue(launcher.awaitExecutionCount(oldPid, 1, Duration.ofSeconds(2)));

            cancellation.cancel("caller cancelled executing script");
            ExecutionResult cancelled = running.get(3, TimeUnit.SECONDS);

            assertEquals(ExecutionStatus.CANCELLED, cancelled.status());
            assertEquals(ErrorCodes.RUNTIME_CANCELLED, cancelled.error().code());
            assertFalse(launcher.isAlive(oldPid));
            // The replacement is a cold process and compiles this first script.
            ExecutionResult recovered = executeRuntime(
                    host, "success", "groovy", 5_000, 15_000,
                    new CancellationSource(), Map.of("value", 9));
            assertEquals(ExecutionStatus.SUCCEEDED, recovered.status());
            assertEquals(9, recovered.output().get("value"));
            assertNotEquals(oldPid, launcher.onlyAlivePid("groovy"));
        }
        assertEquals(0, launcher.alivePids().size());
    }

    @Test
    void nodeTimeoutStartsAfterWorkerAcquisitionAndTimeoutReplacementSucceeds()
            throws Exception {
        Map<String, ResolvedScript> scripts = Map.of(
                "delay", ScriptHostProcessIntegrationTest.script(
                        "delay", "js",
                        "const until = Date.now() + input.ms; while (Date.now() < until) {} "
                                + "return { done: true };"),
                "success", ScriptHostProcessIntegrationTest.script(
                        "success", "js", "return { actual: input.value };"),
                "infinite", ScriptHostProcessIntegrationTest.script(
                        "infinite", "js", "while (true) {}")
        );
        ClasspathWorkerLauncher launcher = new ClasspathWorkerLauncher(tempRoot);
        try (ScriptHostExecutor host = ScriptHostProcessIntegrationTest.createHost(
                ScriptHostProcessIntegrationTest.singleWorkerPool(), scripts, launcher);
             ExecutorService executor = Executors.newFixedThreadPool(2)) {
            long originalPid = launcher.onlyAlivePid("js");
            Future<ScriptExecutionResult> holder = executor.submit(() -> host.execute(
                    ScriptHostProcessIntegrationTest.request(
                            "delay", "js", Map.of("ms", 600), MAX_OUTPUT_BYTES, 2_000)));
            assertTrue(launcher.awaitExecutionCount(originalPid, 1, Duration.ofSeconds(2)));

            Future<ExecutionResult> queued = executor.submit(() -> executeRuntime(
                    host, "success", "js", 150, 5_000,
                    new CancellationSource(), Map.of("value", 11)));
            assertTrue(awaitWaiterCount(host, "js", 1, Duration.ofSeconds(2)));
            assertFalse(queued.isDone());
            assertTrue(holder.get(2, TimeUnit.SECONDS).success());
            ExecutionResult waitedThenSucceeded = queued.get(2, TimeUnit.SECONDS);

            assertEquals(ExecutionStatus.SUCCEEDED, waitedThenSucceeded.status());
            assertEquals(11, waitedThenSucceeded.output().get("value"));
            assertEquals(originalPid, launcher.onlyAlivePid("js"));

            long timedOutPid = launcher.onlyAlivePid("js");
            ExecutionResult timedOut = executeRuntime(
                    host, "infinite", "js", 200, 5_000,
                    new CancellationSource(), Map.of());

            assertEquals(ExecutionStatus.TIMED_OUT, timedOut.status());
            assertEquals(ErrorCodes.SCRIPT_TIMEOUT, timedOut.error().code());
            assertFalse(launcher.isAlive(timedOutPid));
            ExecutionResult recovered = executeRuntime(
                    host, "success", "js", 5_000, 15_000,
                    new CancellationSource(), Map.of("value", 12));
            assertEquals(ExecutionStatus.SUCCEEDED, recovered.status());
            assertEquals(12, recovered.output().get("value"));
            assertNotEquals(timedOutPid, launcher.onlyAlivePid("js"));
        }
        assertEquals(0, launcher.alivePids().size());
    }

    private static Map<String, ResolvedScript> queueScripts() {
        return Map.of(
                "delay", ScriptHostProcessIntegrationTest.script(
                        "delay", "js",
                        "const until = Date.now() + input.ms; while (Date.now() < until) {} "
                                + "return { done: true };"),
                "success", ScriptHostProcessIntegrationTest.script(
                        "success", "js", "return { actual: input.value };")
        );
    }

    private static Future<ScriptExecutionResult> occupyJavaScriptWorker(
            ScriptHostExecutor host,
            ExecutorService executor,
            int durationMs
    ) {
        return executor.submit(() -> host.execute(ScriptHostProcessIntegrationTest.request(
                "delay", "js", Map.of("ms", durationMs), MAX_OUTPUT_BYTES,
                Math.max(2_000, durationMs + 5_000))));
    }

    private static boolean awaitWaiterCount(
            ScriptHostExecutor host,
            String language,
            int expected,
            Duration timeout
    ) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (waiterCount(host, language) != expected && System.nanoTime() < deadline) {
            TimeUnit.MILLISECONDS.sleep(10);
        }
        return waiterCount(host, language) == expected;
    }

    private static int waiterCount(ScriptHostExecutor host, String language) {
        try {
            Field poolsField = ScriptHostExecutor.class.getDeclaredField("pools");
            poolsField.setAccessible(true);
            WorkerPoolManager pools = (WorkerPoolManager) poolsField.get(host);
            Field languagePoolField = WorkerPoolManager.class.getDeclaredField(
                    "groovy".equals(language) ? "groovy" : "javascript");
            languagePoolField.setAccessible(true);
            LanguageWorkerPool pool = (LanguageWorkerPool) languagePoolField.get(pools);
            Field waiterCountField = LanguageWorkerPool.class.getDeclaredField("waiterCount");
            waiterCountField.setAccessible(true);
            return ((AtomicInteger) waiterCountField.get(pool)).get();
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Cannot inspect worker waiter count", failure);
        }
    }

    private static ExecutionResult executeRuntime(
            ScriptHostExecutor host,
            String scriptCode,
            String language,
            long nodeTimeoutMs,
            long chainTimeoutMs,
            CancellationSource cancellation,
            Map<String, Object> input
    ) {
        MutableComponentRegistry components = new MutableComponentRegistry();
        DefaultRuntimeCompiler compiler = new DefaultRuntimeCompiler(
                components, (code, version) -> null);
        TreeChainRuntime runtime = new TreeChainRuntime(
                compiler, components, host, () -> "runtime-integration-execution");
        CompiledChain chain = compiler.compile(document(
                scriptNode(scriptCode, language, nodeTimeoutMs), chainTimeoutMs));
        return runtime.execute(
                chain,
                input,
                new ExecutionOptions(null, TraceSink.noop(), cancellation, Clock.systemUTC(), null, null)
        );
    }

    private static IrDocument document(NodeDefinition root, long timeoutMs) {
        ExecutionLimits defaults = ExecutionLimits.defaults();
        ExecutionLimits limits = new ExecutionLimits(
                timeoutMs,
                defaults.maxIterations(),
                defaults.maxParallelism(),
                defaults.maxDepth(),
                defaults.maxNodeExecutions(),
                MAX_OUTPUT_BYTES
        );
        return new IrDocument(
                "1.1",
                new ChainDefinition("runtime-integration", "runtime-integration", "1", root, List.of()),
                limits,
                UiMetadata.empty()
        );
    }

    private static NodeDefinition scriptNode(
            String scriptCode,
            String language,
            long timeoutMs
    ) {
        return new NodeDefinition(
                "script-node",
                NodeType.SCRIPT,
                null,
                List.of(),
                null,
                null,
                null,
                null,
                Map.of(),
                null,
                null,
                null,
                List.of(),
                null,
                null,
                Map.of(),
                new ResiliencePolicy(timeoutMs, 0, 0),
                null,
                null,
                null,
                null,
                null,
                null,
                Map.of("value", "input.value"),
                Map.of("actual", "output.value"),
                null,
                null,
                language,
                new ScriptReference(scriptCode, "1", "none"),
                Map.of(), null
        );
    }
}
