/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.budget.CancellationSource;
import com.yicore.runtime.budget.Deadline;
import com.yicore.runtime.budget.ExecutionBudget;
import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.compile.DefaultRuntimeCompiler;
import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.context.DefaultExecutionContext;
import com.yicore.runtime.error.ErrorCategory;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.error.RuntimeFailure;
import com.yicore.runtime.ir.ExecutionLimits;
import com.yicore.runtime.ir.ResiliencePolicy;
import com.yicore.runtime.script.ScriptExecutionError;
import com.yicore.runtime.script.ScriptExecutionRequest;
import com.yicore.runtime.script.ScriptExecutionResult;
import com.yicore.runtime.script.ScriptExecutorPort;
import com.yicore.runtime.trace.TraceEventType;
import com.yicore.runtime.trace.TraceSink;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static com.yicore.runtime.execute.InvocationTestSupport.compile;
import static com.yicore.runtime.execute.InvocationTestSupport.compiler;
import static com.yicore.runtime.execute.InvocationTestSupport.document;
import static com.yicore.runtime.execute.InvocationTestSupport.options;
import static com.yicore.runtime.execute.InvocationTestSupport.registry;
import static com.yicore.runtime.execute.InvocationTestSupport.runtime;
import static com.yicore.runtime.execute.InvocationTestSupport.scriptNode;
import static com.yicore.runtime.execute.InvocationTestSupport.whenNode;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScriptNodeExecutionTest {

    @Test
    void passesOnlyExplicitInputAndAppliesOnlyExplicitOutput() {
        AtomicReference<ScriptExecutionRequest> captured = new AtomicReference<>();
        ScriptExecutorPort scripts = request -> {
            captured.set(request);
            return new ScriptExecutionResult(
                    true,
                    Map.of("total", 7, "unmapped", "script-only"),
                    null
            );
        };
        MutableComponentRegistry components = registry();
        DefaultRuntimeCompiler compiler = compiler(components, (code, version) -> null);
        TreeChainRuntime runtime = runtime(compiler, components, scripts);

        ExecutionResult result = runtime.execute(
                compile(compiler, document("script-chain", "1",
                        scriptNode("script-node",
                                Map.of("name", "input.allowed"),
                                Map.of("total", "output.amount"),
                                null))),
                Map.of("allowed", "Ada", "secret", "hidden"),
                options()
        );

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(Map.of("amount", 7), result.output());
        ScriptExecutionRequest request = captured.get();
        assertNotNull(request);
        assertEquals(Map.of("name", "Ada"), request.input());
        assertEquals(InvocationTestSupport.EXECUTION_ID, request.executionId());
        assertEquals("script-node", request.nodeId());
        assertEquals("groovy", request.language());
        assertEquals("price-script", request.scriptCode());
        assertEquals("2.0", request.version());
        assertEquals(30_000, request.timeoutMs());
        assertEquals(10L * 1024 * 1024, request.maxOutputBytes());
        assertTrue(result.trace().stream().anyMatch(event ->
                event.type() == TraceEventType.SCRIPT_PROCESS_STARTED));
        assertTrue(result.trace().stream().anyMatch(event ->
                event.type() == TraceEventType.SCRIPT_PROCESS_STARTED
                        && "none".equals(event.details().get("functionLibraryVersion"))));
        assertTrue(result.trace().stream().anyMatch(event ->
                event.type() == TraceEventType.SCRIPT_PROCESS_FINISHED));
    }

    @Test
    void emptyInputMapDoesNotLeakAnyParentContext() {
        AtomicReference<Map<String, Object>> captured = new AtomicReference<>();
        ScriptExecutorPort scripts = request -> {
            captured.set(request.input());
            return new ScriptExecutionResult(true, Map.of(), null);
        };
        MutableComponentRegistry components = registry();
        DefaultRuntimeCompiler compiler = compiler(components, (code, version) -> null);
        TreeChainRuntime runtime = runtime(compiler, components, scripts);

        ExecutionResult result = runtime.execute(
                compile(compiler, document("script-chain", "1",
                        scriptNode("script-node", Map.of(), Map.of(), null))),
                Map.of("secret", "hidden"),
                options()
        );

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(Map.of(), captured.get());
        assertEquals(Map.of(), result.output());
    }

    @Test
    void stableScriptFailureIsPreserved() {
        ScriptExecutorPort failedPort = request -> new ScriptExecutionResult(false, null,
                new ScriptExecutionError(
                        ErrorCodes.SCRIPT_RUNTIME,
                        "Script execution failed safely",
                        true,
                        Map.of("phase", "execute")
                ));
        ExecutionResult failed = execute(failedPort, null);

        assertEquals(ExecutionStatus.FAILED, failed.status());
        assertEquals(ErrorCodes.SCRIPT_RUNTIME, failed.error().code());
        assertEquals("script-node", failed.error().nodeId());
        assertEquals(ErrorCategory.SCRIPT, failed.error().category());
        assertTrue(failed.error().retryable());
        assertEquals(Map.of("phase", "execute"), failed.error().details());

    }

    @Test
    void retryableScriptFailureSucceedsOnThirdAttempt() {
        AtomicInteger calls = new AtomicInteger();
        List<Long> timeouts = new ArrayList<>();
        ScriptExecutorPort scripts = request -> {
            timeouts.add(request.timeoutMs());
            return calls.incrementAndGet() < 3
                    ? new ScriptExecutionResult(false, null,
                            new ScriptExecutionError(ErrorCodes.SCRIPT_RUNTIME, "retry", true, Map.of()))
                    : new ScriptExecutionResult(true, Map.of("done", true), null);
        };

        ExecutionResult result = execute(scripts, new ResiliencePolicy(500, 2, 0));

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(3, calls.get());
        assertEquals(List.of(500L, 500L, 500L), timeouts);
        assertEquals(Map.of("done", true), result.output());
        assertEquals(3, result.trace().stream()
                .filter(event -> event.type() == TraceEventType.ATTEMPT_STARTED)
                .count());
        assertEquals(3, result.trace().stream()
                .filter(event -> event.type() == TraceEventType.ATTEMPT_FINISHED)
                .count());
    }

    @Test
    void hostScriptTimeoutMapsToStableTimedOutFailure() {
        ScriptExecutorPort scripts = request -> new ScriptExecutionResult(false, null,
                new ScriptExecutionError(
                        ErrorCodes.SCRIPT_TIMEOUT,
                        "Sandbox timed out",
                        false,
                        Map.of()
                ));

        ExecutionResult result = execute(scripts, new ResiliencePolicy(50, 0, 0));

        assertEquals(ExecutionStatus.TIMED_OUT, result.status());
        assertEquals(ErrorCodes.SCRIPT_TIMEOUT, result.error().code());
        assertEquals(ErrorCategory.TIMEOUT, result.error().category());
        assertEquals("script-node", result.error().nodeId());
    }

    @Test
    void runtimeDoesNotApplyRequestTimeoutWhileWaitingForScriptPort() {
        AtomicReference<Long> timeout = new AtomicReference<>();
        ScriptExecutorPort scripts = request -> {
            timeout.set(request.timeoutMs());
            try {
                TimeUnit.MILLISECONDS.sleep(100);
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new CancellationException("unexpected Runtime timeout");
            }
            return new ScriptExecutionResult(true, Map.of("done", true), null);
        };

        ExecutionResult result = execute(scripts, new ResiliencePolicy(20, 0, 0));

        assertEquals(20L, timeout.get());
        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(Map.of("done", true), result.output());
    }

    @Test
    void chainDeadlineInterruptsScriptPortAndWaitsForCleanup() {
        MutableClock clock = new MutableClock(InvocationTestSupport.NOW);
        CountDownLatch started = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean();
        AtomicBoolean cleaned = new AtomicBoolean();
        ScriptExecutorPort scripts = request -> {
            started.countDown();
            clock.advanceMillis(80);
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException expected) {
                interrupted.set(true);
            } finally {
                finishDelayedCleanup(cleaned);
            }
            return new ScriptExecutionResult(true, Map.of("done", true), null);
        };
        MutableComponentRegistry components = registry();
        DefaultRuntimeCompiler compiler = compiler(components, (code, version) -> null);
        TreeChainRuntime runtime = runtime(compiler, components, scripts);
        ExecutionLimits defaults = ExecutionLimits.defaults();
        ExecutionLimits bounded = new ExecutionLimits(
                80, defaults.maxIterations(), defaults.maxParallelism(), defaults.maxDepth(),
                defaults.maxNodeExecutions(), defaults.maxContextBytes()
        );

        ExecutionResult result = runtime.execute(
                compile(compiler, InvocationTestSupport.document(
                        "script-chain", "1",
                        scriptNode("script-node", Map.of(), Map.of("done", "output.done"),
                                new ResiliencePolicy(20, 0, 0)),
                        List.of(), bounded)),
                Map.of(),
                new ExecutionOptions(null, TraceSink.noop(), new CancellationSource(), clock, null, null)
        );

        assertEquals(0, started.getCount());
        assertEquals(ExecutionStatus.TIMED_OUT, result.status());
        assertEquals(ErrorCodes.RUNTIME_TIMEOUT, result.error().code());
        assertEquals("Execution deadline exceeded", result.error().message());
        assertEquals("script-node", result.error().nodeId());
        assertTrue(interrupted.get());
        assertTrue(cleaned.get());
        assertEquals(Map.of(), result.output());
    }

    @Test
    void preCancelledContextStopsABlockingPortInvocation() {
        CancellationSource cancellation = new CancellationSource();
        cancellation.cancel("caller cancelled");
        Fixture fixture = fixture(cancellation);
        CountDownLatch never = new CountDownLatch(1);

        RuntimeFailure failure = assertThrows(RuntimeFailure.class, () ->
                ScriptPortInvocation.invoke(() -> {
                    never.await();
                    return "unexpected";
                }, fixture.chain().root(), fixture.context()));

        assertEquals(ErrorCodes.RUNTIME_CANCELLED, failure.error().code());
        assertEquals("caller cancelled", failure.error().message());
    }

    private static Fixture fixture(CancellationSource cancellation) {
        MutableComponentRegistry components = InvocationTestSupport.registry();
        DefaultRuntimeCompiler compiler = compiler(components, (code, version) -> null);
        CompiledChain chain = compile(compiler, document(
                "script-port-chain", "1", scriptNode("script", Map.of(), Map.of(), null)));
        ExecutionOptions options = new ExecutionOptions(
                null,
                TraceSink.noop(), cancellation, InvocationTestSupport.options().clock(), null, null);
        ExecutionBudget budget = new ExecutionBudget(chain.limits());
        NodeExecutionContext context = new NodeExecutionContext(
                InvocationTestSupport.EXECUTION_ID,
                chain,
                new DefaultExecutionContext(Map.of(), Map.of(), Map.of(
                        "executionId", InvocationTestSupport.EXECUTION_ID,
                        "chainCode", chain.code(),
                        "chainVersion", chain.version(),
                        "startedAt", InvocationTestSupport.NOW.toString()
                )),
                budget,
                budget.rootPath(),
                options,
                TraceSink.noop(),
                components,
                null,
                cancellation.token(),
                Deadline.after(Duration.ofMillis(chain.limits().timeoutMs()), options.clock())
        );
        return new Fixture(chain, context);
    }

    private record Fixture(CompiledChain chain, NodeExecutionContext context) {
    }

    @Test
    void externalCancellationInterruptsScriptPortAndWaitsForCleanup() {
        CancellationSource cancellation = new CancellationSource();
        CountDownLatch started = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean();
        AtomicBoolean cleaned = new AtomicBoolean();
        ScriptExecutorPort scripts = request -> {
            started.countDown();
            try {
                Thread.sleep(200);
                cancellation.cancel("caller cancelled");
                new CountDownLatch(1).await();
            } catch (InterruptedException expected) {
                interrupted.set(true);
            } finally {
                finishDelayedCleanup(cleaned);
            }
            return new ScriptExecutionResult(true, Map.of("done", true), null);
        };
        MutableComponentRegistry components = registry();
        DefaultRuntimeCompiler compiler = compiler(components, (code, version) -> null);
        TreeChainRuntime runtime = runtime(compiler, components, scripts);

        ExecutionResult result = runtime.execute(
                compile(compiler, document("script-chain", "1",
                        scriptNode("script-node", Map.of(), Map.of("done", "output.done"),
                                new ResiliencePolicy(20, 0, 0)))),
                Map.of(),
                new ExecutionOptions(null, TraceSink.noop(), cancellation, Clock.systemUTC(), null, null)
        );

        assertEquals(0, started.getCount());
        assertEquals(ExecutionStatus.CANCELLED, result.status());
        assertEquals(ErrorCodes.RUNTIME_CANCELLED, result.error().code());
        assertEquals("caller cancelled", result.error().message());
        assertEquals("script-node", result.error().nodeId());
        assertTrue(interrupted.get());
        assertTrue(cleaned.get());
        assertEquals(Map.of(), result.output());
    }

    @Test
    void directExecutorDeadlineInterruptsScriptPort() {
        MutableClock clock = new MutableClock(InvocationTestSupport.NOW);
        AtomicBoolean interrupted = new AtomicBoolean();
        ScriptExecutorPort scripts = request -> {
            clock.advanceMillis(80);
            try {
                new CountDownLatch(1).await(1, TimeUnit.SECONDS);
            } catch (InterruptedException expected) {
                interrupted.set(true);
                Thread.currentThread().interrupt();
            }
            return new ScriptExecutionResult(true, Map.of(), null);
        };

        ExecutionResult result = executeWithOptions(
                scripts,
                new CancellationSource(),
                clock,
                Runnable::run,
                limitsWithTimeout(80)
        );

        assertEquals(ExecutionStatus.TIMED_OUT, result.status());
        assertEquals(ErrorCodes.RUNTIME_TIMEOUT, result.error().code());
        assertTrue(interrupted.get());
    }

    @Test
    void directExecutorCancellationInterruptsScriptPort() throws Exception {
        CancellationSource cancellation = new CancellationSource();
        CountDownLatch started = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean();
        Thread canceller = Thread.startVirtualThread(() -> {
            try {
                started.await();
                cancellation.cancel("cancel direct executor script");
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
            }
        });
        ScriptExecutorPort scripts = request -> {
            started.countDown();
            try {
                new CountDownLatch(1).await(1, TimeUnit.SECONDS);
            } catch (InterruptedException expected) {
                interrupted.set(true);
                Thread.currentThread().interrupt();
            }
            return new ScriptExecutionResult(true, Map.of(), null);
        };

        ExecutionResult result = executeWithOptions(
                scripts,
                cancellation,
                Clock.systemUTC(),
                Runnable::run,
                ExecutionLimits.defaults()
        );
        canceller.join();

        assertEquals(ExecutionStatus.CANCELLED, result.status());
        assertEquals(ErrorCodes.RUNTIME_CANCELLED, result.error().code());
        assertTrue(interrupted.get());
    }

    @Test
    void scriptPortDoesNotUseBlockingOptionsExecutor() {
        AtomicBoolean called = new AtomicBoolean();
        AtomicInteger executorCalls = new AtomicInteger();
        CountDownLatch releaseExecutor = new CountDownLatch(1);
        ScriptExecutorPort scripts = request -> {
            called.set(true);
            return new ScriptExecutionResult(true, Map.of(), null);
        };
        Executor blockingExecutor = command -> {
            executorCalls.incrementAndGet();
            try {
                releaseExecutor.await();
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
            }
        };

        try {
            ExecutionResult result = executeWithOptions(
                    scripts,
                    new CancellationSource(),
                    Clock.systemUTC(),
                    blockingExecutor,
                    limitsWithTimeout(80)
            );

            assertEquals(ExecutionStatus.SUCCEEDED, result.status());
            assertTrue(called.get());
            assertEquals(0, executorCalls.get());
        } finally {
            releaseExecutor.countDown();
        }
    }

    @Test
    void scriptPortDoesNotUseRejectingOptionsExecutor() {
        AtomicBoolean called = new AtomicBoolean();
        AtomicInteger executorCalls = new AtomicInteger();
        ScriptExecutorPort scripts = request -> {
            called.set(true);
            return new ScriptExecutionResult(true, Map.of(), null);
        };
        Executor rejectingExecutor = command -> {
            executorCalls.incrementAndGet();
            throw new RejectedExecutionException("reject script submission");
        };

        ExecutionResult result = executeWithOptions(
                scripts,
                new CancellationSource(),
                Clock.systemUTC(),
                rejectingExecutor,
                ExecutionLimits.defaults()
        );

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertTrue(called.get());
        assertEquals(0, executorCalls.get());
    }

    @Test
    void cancellationWinsWhenScriptPortThrowsAfterControlTakesEffect() {
        CancellationSource cancellation = new CancellationSource();
        ControlCheckClock clock = new ControlCheckClock(InvocationTestSupport.NOW);
        ScriptExecutorPort scripts = request -> {
            clock.awaitNextControlCheck();
            cancellation.cancel("cancel before port failure");
            throw new IllegalStateException("late port failure");
        };

        ExecutionResult result = executeWithOptions(
                scripts,
                cancellation,
                clock,
                command -> Thread.startVirtualThread(command),
                ExecutionLimits.defaults()
        );

        assertEquals(ExecutionStatus.CANCELLED, result.status());
        assertEquals(ErrorCodes.RUNTIME_CANCELLED, result.error().code());
        assertEquals("cancel before port failure", result.error().message());
    }

    @Test
    void deadlineWinsWhenScriptPortThrowsAfterControlTakesEffect() {
        ControlCheckClock clock = new ControlCheckClock(InvocationTestSupport.NOW);
        ScriptExecutorPort scripts = request -> {
            clock.awaitNextControlCheck();
            clock.advanceMillis(80);
            throw new IllegalStateException("late port failure");
        };

        ExecutionResult result = executeWithOptions(
                scripts,
                new CancellationSource(),
                clock,
                command -> Thread.startVirtualThread(command),
                limitsWithTimeout(80)
        );

        assertEquals(ExecutionStatus.TIMED_OUT, result.status());
        assertEquals(ErrorCodes.RUNTIME_TIMEOUT, result.error().code());
    }

    @Test
    void hostCancellationExceptionMapsToRuntimeCancellation() {
        ExecutionResult result = execute(request -> {
            throw new CancellationException("host cancelled");
        }, null);

        assertEquals(ExecutionStatus.CANCELLED, result.status());
        assertEquals(ErrorCodes.RUNTIME_CANCELLED, result.error().code());
        assertEquals("script-node", result.error().nodeId());
    }

    @Test
    void portExceptionAndMissingPortMapToStableScriptErrors() {
        ExecutionResult exception = execute(request -> {
            throw new IllegalStateException("private exception");
        }, null);

        assertEquals(ExecutionStatus.FAILED, exception.status());
        assertEquals(ErrorCodes.SCRIPT_RUNTIME, exception.error().code());
        assertEquals("Script execution failed", exception.error().message());
        assertEquals(Map.of(), exception.error().details());
        assertFalse(exception.error().retryable());

        ExecutionResult missing = execute(null, null);

        assertEquals(ExecutionStatus.FAILED, missing.status());
        assertEquals(ErrorCodes.SCRIPT_WORKER_START, missing.error().code());
    }

    @Test
    void scriptInsideWhenDoesNotSelfDeadlockOnProvidedSingleThreadExecutor() {
        AtomicBoolean called = new AtomicBoolean();
        ScriptExecutorPort scripts = request -> {
            called.set(true);
            return new ScriptExecutionResult(true, Map.of(), null);
        };
        MutableComponentRegistry components = registry();
        DefaultRuntimeCompiler compiler = compiler(components, (code, version) -> null);
        TreeChainRuntime runtime = runtime(compiler, components, scripts);
        ExecutionLimits defaults = ExecutionLimits.defaults();
        ExecutionLimits bounded = new ExecutionLimits(
                500, defaults.maxIterations(), defaults.maxParallelism(), defaults.maxDepth(),
                defaults.maxNodeExecutions(), defaults.maxContextBytes()
        );
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            ExecutionResult result = runtime.execute(
                    compile(compiler, InvocationTestSupport.document(
                            "script-chain", "1",
                            whenNode("parallel", scriptNode("script-node", Map.of(), Map.of(), null)),
                            List.of(), bounded)),
                    Map.of(),
                    new ExecutionOptions(
                            null,
                            com.yicore.runtime.trace.TraceSink.noop(),
                            new CancellationSource(),
                            java.time.Clock.fixed(
                                    InvocationTestSupport.NOW, java.time.ZoneOffset.UTC),
                            executor,
                            null
                    )
            );

            assertEquals(ExecutionStatus.SUCCEEDED, result.status());
            assertTrue(called.get());
        } finally {
            executor.close();
        }
    }

    private static ExecutionResult execute(ScriptExecutorPort scripts, ResiliencePolicy resilience) {
        MutableComponentRegistry components = registry();
        DefaultRuntimeCompiler compiler = compiler(components, (code, version) -> null);
        TreeChainRuntime runtime = runtime(compiler, components, scripts);
        return runtime.execute(
                compile(compiler, document("script-chain", "1",
                        scriptNode("script-node", Map.of(), Map.of("done", "output.done"), resilience))),
                Map.of(),
                options()
        );
    }

    private static ExecutionResult executeWithOptions(
            ScriptExecutorPort scripts,
            CancellationSource cancellation,
            Clock clock,
            Executor executor,
            ExecutionLimits limits
    ) {
        MutableComponentRegistry components = registry();
        DefaultRuntimeCompiler compiler = compiler(components, (code, version) -> null);
        TreeChainRuntime runtime = runtime(compiler, components, scripts);
        return runtime.execute(
                compile(compiler, InvocationTestSupport.document(
                        "script-chain", "1",
                        scriptNode("script-node", Map.of(), Map.of(), null),
                        List.of(), limits)),
                Map.of(),
                new ExecutionOptions(null, TraceSink.noop(), cancellation, clock, executor, null)
        );
    }

    private static ExecutionLimits limitsWithTimeout(long timeoutMs) {
        ExecutionLimits defaults = ExecutionLimits.defaults();
        return new ExecutionLimits(
                timeoutMs, defaults.maxIterations(), defaults.maxParallelism(), defaults.maxDepth(),
                defaults.maxNodeExecutions(), defaults.maxContextBytes()
        );
    }

    private static void finishDelayedCleanup(AtomicBoolean cleaned) {
        try {
            TimeUnit.MILLISECONDS.sleep(350);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
        }
        cleaned.set(true);
    }

    private static final class MutableClock extends Clock {
        private final AtomicReference<Instant> current;

        private MutableClock(Instant current) {
            this.current = new AtomicReference<>(current);
        }

        private void advanceMillis(long milliseconds) {
            current.updateAndGet(value -> value.plusMillis(milliseconds));
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current.get();
        }
    }

    private static final class ControlCheckClock extends Clock {
        private final Thread controlThread = Thread.currentThread();
        private final AtomicReference<Instant> current;
        private final AtomicBoolean armed = new AtomicBoolean();
        private final CountDownLatch controlChecked = new CountDownLatch(1);

        private ControlCheckClock(Instant current) {
            this.current = new AtomicReference<>(current);
        }

        private void awaitNextControlCheck() {
            armed.set(true);
            try {
                if (!controlChecked.await(1, TimeUnit.SECONDS)) {
                    throw new AssertionError("Runtime did not recheck script control state");
                }
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Script port interrupted before control check", failure);
            }
        }

        private void advanceMillis(long milliseconds) {
            current.updateAndGet(value -> value.plusMillis(milliseconds));
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            Instant snapshot = current.get();
            if (armed.get() && Thread.currentThread() == controlThread) {
                controlChecked.countDown();
            }
            return snapshot;
        }
    }
}
