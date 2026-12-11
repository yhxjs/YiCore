/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.budget.CancellationSource;
import com.yicore.runtime.compile.DefaultRuntimeCompiler;
import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.component.VoidResult;
import com.yicore.runtime.error.ErrorCategory;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.error.ExecutionError;
import com.yicore.runtime.error.RuntimeFailure;
import com.yicore.runtime.ir.NodeDefinition;
import com.yicore.runtime.ir.ResiliencePolicy;
import com.yicore.runtime.script.ScriptExecutionResult;
import com.yicore.runtime.script.ScriptExecutorPort;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static com.yicore.runtime.execute.ResilienceTestSupport.action;
import static com.yicore.runtime.execute.ResilienceTestSupport.breakNode;
import static com.yicore.runtime.execute.ResilienceTestSupport.compile;
import static com.yicore.runtime.execute.ResilienceTestSupport.componentNode;
import static com.yicore.runtime.execute.ResilienceTestSupport.forNode;
import static com.yicore.runtime.execute.ResilienceTestSupport.haltNode;
import static com.yicore.runtime.execute.ResilienceTestSupport.limitsWithTimeout;
import static com.yicore.runtime.execute.ResilienceTestSupport.options;
import static com.yicore.runtime.execute.ResilienceTestSupport.registry;
import static com.yicore.runtime.execute.ResilienceTestSupport.runtime;
import static com.yicore.runtime.execute.ResilienceTestSupport.thenNode;
import static com.yicore.runtime.execute.ResilienceTestSupport.tryNode;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TryCatchFinallyTest {

    @ParameterizedTest
    @ValueSource(strings = {"YC-COMPONENT-*", "*-FAILED", "YC-*-FAILED"})
    void catchMatchesPrefixSuffixAndGeneralGlobWithReadOnlyScopedError(String pattern) {
        AtomicBoolean writeRejected = new AtomicBoolean();
        AtomicBoolean scopeRemoved = new AtomicBoolean();
        MutableComponentRegistry components = registry(
                action("fail", request -> {
                    throw new IllegalStateException("private");
                }),
                action("catch", request -> {
                    assertEquals(ErrorCodes.COMPONENT_FAILED, request.input().get("failure.code"));
                    assertEquals("fail-node", request.input().get("failure.nodeId"));
                    try {
                        request.vars().set("failure.code", "changed");
                    } catch (IllegalArgumentException expected) {
                        writeRejected.set(true);
                    }
                    request.vars().set("output.caught", true);
                    return VoidResult.INSTANCE;
                }),
                action("after", request -> {
                    scopeRemoved.set(!request.input().contains("failure.code"));
                    return VoidResult.INSTANCE;
                })
        );
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult result = runtime.execute(
                compile(components, thenNode("root",
                        tryNode("try", componentNode("fail-node", "fail"),
                                componentNode("catch-node", "catch"), List.of(pattern), "failure", null),
                        componentNode("after-node", "after"))),
                Map.of(),
                options()
        );

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(Map.of("caught", true), result.output());
        assertTrue(writeRejected.get());
        assertTrue(scopeRemoved.get());
    }

    @Test
    void unmatchedCatchRethrowsWithoutRunningCatchBody() {
        AtomicInteger catches = new AtomicInteger();
        MutableComponentRegistry components = registry(
                action("fail", request -> {
                    throw new IllegalStateException("private");
                }),
                action("catch", request -> {
                    catches.incrementAndGet();
                    return VoidResult.INSTANCE;
                })
        );
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult result = runtime.execute(
                compile(components, tryNode("try", componentNode("fail-node", "fail"),
                        componentNode("catch-node", "catch"), List.of("YC-RUNTIME-*"), "failure", null)),
                Map.of(),
                options()
        );

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.COMPONENT_FAILED, result.error().code());
        assertEquals(0, catches.get());
    }

    @Test
    void finallyRunsAfterSuccessAndFailureAndOnlyFinallyFailureBecomesPrimary() {
        AtomicInteger cleanups = new AtomicInteger();
        MutableComponentRegistry components = registry(
                action("success", request -> VoidResult.INSTANCE),
                action("fail", request -> {
                    throw new IllegalStateException("private");
                }),
                action("cleanup", request -> {
                    cleanups.incrementAndGet();
                    request.vars().set("output.cleaned", cleanups.get());
                    return VoidResult.INSTANCE;
                })
        );
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult success = runtime.execute(
                compile(components, tryNode("success-try", componentNode("success-node", "success"),
                        null, List.of(), null, componentNode("success-finally", "cleanup"))),
                Map.of(), options());
        ExecutionResult failure = runtime.execute(
                compile(components, tryNode("failure-try", componentNode("fail-node", "fail"),
                        null, List.of(), null, componentNode("failure-finally", "cleanup"))),
                Map.of(), options());

        assertEquals(ExecutionStatus.SUCCEEDED, success.status());
        assertEquals(ExecutionStatus.FAILED, failure.status());
        assertEquals(ErrorCodes.COMPONENT_FAILED, failure.error().code());
        assertEquals(Map.of("cleaned", 1), success.output());
        assertEquals(Map.of("cleaned", 2), failure.output());

        ExecutionResult onlyFinallyFails = runtime.execute(
                compile(components, tryNode("final-fail-try", componentNode("success-two", "success"),
                        null, List.of(), null, componentNode("final-fail", "fail"))),
                Map.of(), options());
        assertEquals(ExecutionStatus.FAILED, onlyFinallyFails.status());
        assertEquals("final-fail", onlyFinallyFails.error().nodeId());
    }

    @Test
    void bodyFailureRemainsPrimaryAndFinallyFailureIsSuppressed() {
        MutableComponentRegistry components = registry(
                action("body-fail", request -> {
                    throw new IllegalStateException("body private");
                }),
                action("finally-fail", request -> {
                    throw new IllegalStateException("finally private");
                })
        );
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult result = runtime.execute(
                compile(components, tryNode("try", componentNode("body-node", "body-fail"),
                        null, List.of(), null, componentNode("finally-node", "finally-fail"))),
                Map.of(), options());

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals("body-node", result.error().nodeId());
        assertEquals(1, result.error().suppressedErrors().size());
        assertEquals("finally-node", result.error().suppressedErrors().getFirst().nodeId());
    }

    @Test
    void failedHaltRemainsPrimaryAndFinallyFailureIsSuppressed() {
        MutableComponentRegistry components = registry(action("finally-fail", request -> {
            throw new IllegalStateException("finally private");
        }));
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult result = runtime.execute(
                compile(components, tryNode("try", haltNode("halt", "FAILURE"),
                        null, List.of(), null, componentNode("finally-node", "finally-fail"))),
                Map.of(), options());

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.RUNTIME_HALTED, result.error().code());
        assertEquals("halt", result.error().nodeId());
        assertEquals(1, result.error().suppressedErrors().size());
        assertEquals("finally-node", result.error().suppressedErrors().getFirst().nodeId());
    }

    @Test
    void finallyRunsForCancellationAndTimeout() {
        CancellationSource cancellation = new CancellationSource();
        MutableClock clock = new MutableClock(ResilienceTestSupport.NOW);
        AtomicInteger cleanups = new AtomicInteger();
        MutableComponentRegistry components = registry(
                action("cancel", request -> {
                    cancellation.cancel("stop");
                    request.cancellation().throwIfCancelled("cancel-node");
                    return VoidResult.INSTANCE;
                }),
                action("timeout", request -> {
                    clock.advance(Duration.ofMillis(101));
                    request.deadline().throwIfExpired("timeout-node");
                    return VoidResult.INSTANCE;
                }),
                action("cleanup", request -> {
                    cleanups.incrementAndGet();
                    request.vars().set("output.cleanup", cleanups.get());
                    return VoidResult.INSTANCE;
                })
        );
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult cancelled = runtime.execute(
                compile(components, tryNode("cancel-try", componentNode("cancel-node", "cancel"),
                        null, List.of(), null, componentNode("cancel-finally", "cleanup"))),
                Map.of(), options(Clock.fixed(ResilienceTestSupport.NOW, ZoneId.of("UTC")),
                        cancellation, event -> { }));
        ExecutionResult timedOut = runtime.execute(
                compile(components, tryNode("timeout-try", componentNode("timeout-node", "timeout"),
                        null, List.of(), null, componentNode("timeout-finally", "cleanup")),
                        limitsWithTimeout(100)),
                Map.of(), options(clock, new CancellationSource(), event -> { }));

        assertEquals(ExecutionStatus.CANCELLED, cancelled.status());
        assertEquals(Map.of("cleanup", 1), cancelled.output());
        assertEquals(ExecutionStatus.TIMED_OUT, timedOut.status());
        assertEquals(Map.of("cleanup", 2), timedOut.output());
    }

    @Test
    void finallyRunsForBreakAndHaltAndLoopScopeIsGoneForHalt() {
        AtomicInteger cleanups = new AtomicInteger();
        AtomicBoolean haltScopeGone = new AtomicBoolean();
        MutableComponentRegistry components = registry(
                action("cleanup", request -> {
                    cleanups.incrementAndGet();
                    return VoidResult.INSTANCE;
                }),
                action("halt-cleanup", request -> {
                    haltScopeGone.set(!request.input().contains("loop.index"));
                    return VoidResult.INSTANCE;
                })
        );
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult broken = runtime.execute(
                compile(components, forNode("loop", 1,
                        tryNode("try-break", breakNode("break"), null, List.of(), null,
                                componentNode("break-finally", "cleanup")))),
                Map.of(), options());
        ExecutionResult halted = runtime.execute(
                compile(components, tryNode("try-halt",
                        forNode("halt-loop", 1, haltNode("halt", "SUCCESS")),
                        null, List.of(), null, componentNode("halt-finally", "halt-cleanup"))),
                Map.of(), options());

        assertEquals(ExecutionStatus.SUCCEEDED, broken.status());
        assertEquals(1, cleanups.get());
        assertEquals(ExecutionStatus.HALTED, halted.status());
        assertTrue(haltScopeGone.get());
        assertNull(halted.error());
    }

    @Test
    void loopScopeIsGoneBeforeFinallyHandlesLoopBodyFailure() {
        AtomicBoolean scopeGone = new AtomicBoolean();
        MutableComponentRegistry components = registry(
                action("fail", request -> {
                    throw new IllegalStateException("private");
                }),
                action("inspect", request -> {
                    scopeGone.set(!request.input().contains("loop.index"));
                    return VoidResult.INSTANCE;
                })
        );
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult result = runtime.execute(
                compile(components, tryNode("try",
                        forNode("loop", 1, componentNode("fail-node", "fail")),
                        null, List.of(), null, componentNode("finally-node", "inspect"))),
                Map.of(), options());

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertTrue(scopeGone.get());
    }

    @Test
    @Timeout(10)
    void cleanupLoopSharesOneDeadlineAcrossAllComponents() {
        AtomicInteger calls = new AtomicInteger();
        MutableComponentRegistry components = registry(
                action("noop", request -> VoidResult.INSTANCE),
                action("cleanup", request -> {
                    calls.incrementAndGet();
                    Thread.sleep(100);
                    return VoidResult.INSTANCE;
                }));

        ExecutionResult result = runtime(components).execute(
                compile(components, tryNode("guard", componentNode("body", "noop"),
                        null, List.of(), null,
                        forNode("cleanup-loop", 12, componentNode("cleanup-node", "cleanup"))),
                        limitsWithTimeout(300)), Map.of(), options());

        assertEquals(ExecutionStatus.TIMED_OUT, result.status());
        assertTrue(calls.get() > 0 && calls.get() < 12,
                "the cleanup loop must stop before giving every call a new timeout");
    }

    @Test
    @Timeout(10)
    void cleanupRetryBackoffConsumesTheSameDeadline() {
        AtomicInteger attempts = new AtomicInteger();
        MutableComponentRegistry components = registry(
                action("noop", request -> VoidResult.INSTANCE),
                action("flaky", request -> {
                    attempts.incrementAndGet();
                    throw new RuntimeFailure(new ExecutionError(ErrorCodes.COMPONENT_FAILED,
                            "retry", request.nodeId(), "flaky", ErrorCategory.COMPONENT,
                            true, Map.of(), List.of()));
                }));

        ExecutionResult result = runtime(components).execute(
                compile(components, tryNode("guard", componentNode("body", "noop"),
                        null, List.of(), null,
                        componentNode("cleanup-node", "flaky", new ResiliencePolicy(0, 3, 600))),
                        limitsWithTimeout(200)), Map.of(), options());

        assertEquals(ExecutionStatus.TIMED_OUT, result.status());
        assertEquals(1, attempts.get(), "the retry interval already exhausts the cleanup budget");
    }

    @Test
    @Timeout(10)
    void nestedFinallyScriptsReceiveOnlyTheSharedRemainingBudget() {
        List<Long> timeouts = new CopyOnWriteArrayList<>();
        ScriptExecutorPort scripts = request -> {
            timeouts.add(request.timeoutMs());
            try {
                Thread.sleep(80);
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new AssertionError("script budget expired unexpectedly", failure);
            }
            return new ScriptExecutionResult(true, Map.of(), null);
        };
        MutableComponentRegistry components = registry(action("noop", request -> VoidResult.INSTANCE));
        NodeDefinition cleanup = thenNode("cleanup",
                InvocationTestSupport.scriptNode("first", Map.of(), Map.of(), null),
                tryNode("nested", componentNode("nested-body", "noop"), null, List.of(), null,
                        InvocationTestSupport.scriptNode("second", Map.of(), Map.of(), null)));

        ExecutionResult result = executeScripts(components, scripts, cleanup, 1_000);

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(2, timeouts.size());
        assertTrue(timeouts.get(1) <= timeouts.get(0) - 50,
                "nested finally must inherit elapsed cleanup time instead of starting a fresh budget");
    }

    @Test
    @Timeout(10)
    void cleanupDeadlineInterruptsAScriptPortThatIgnoresItsTimeoutArgument() {
        AtomicBoolean interrupted = new AtomicBoolean();
        ScriptExecutorPort scripts = request -> {
            try {
                Thread.sleep(2_000);
            } catch (InterruptedException failure) {
                interrupted.set(true);
                Thread.currentThread().interrupt();
                throw new CancellationException("cleanup interrupted");
            }
            return new ScriptExecutionResult(true, Map.of(), null);
        };
        MutableComponentRegistry components = registry(action("noop", request -> VoidResult.INSTANCE));

        ExecutionResult result = executeScripts(components, scripts,
                InvocationTestSupport.scriptNode("cleanup-script", Map.of(), Map.of(), null), 200);

        assertEquals(ExecutionStatus.TIMED_OUT, result.status());
        assertTrue(interrupted.get(), "the host call must be cancelled when the cleanup deadline expires");
    }

    @Test
    @Timeout(10)
    void cancellationDoesNotPreventCooperativeCleanupFromUsingItsFreshBudget() {
        CancellationSource cancellation = new CancellationSource();
        AtomicBoolean cleaned = new AtomicBoolean();
        MutableComponentRegistry components = registry(
                action("cancel", request -> {
                    cancellation.cancel("stop");
                    request.cancellation().throwIfCancelled(request.nodeId());
                    return VoidResult.INSTANCE;
                }),
                action("cleanup", request -> {
                    request.cancellation().throwIfCancelled(request.nodeId());
                    request.deadline().throwIfExpired(request.nodeId());
                    cleaned.set(true);
                    return VoidResult.INSTANCE;
                }));

        ExecutionResult result = runtime(components).execute(
                compile(components, tryNode("guard", componentNode("body", "cancel"),
                        null, List.of(), null, componentNode("cleanup-node", "cleanup"))), Map.of(),
                options(java.time.Clock.systemUTC(), cancellation, event -> { }));

        assertEquals(ExecutionStatus.CANCELLED, result.status());
        assertTrue(cleaned.get());
        assertTrue(result.error().suppressedErrors().isEmpty());
    }

    private static ExecutionResult executeScripts(
            MutableComponentRegistry components, ScriptExecutorPort scripts,
            NodeDefinition cleanup, long timeoutMs
    ) {
        DefaultRuntimeCompiler compiler = InvocationTestSupport.compiler(components, (code, version) -> null);
        TreeChainRuntime runtime = InvocationTestSupport.runtime(compiler, components, scripts);
        return runtime.execute(InvocationTestSupport.compile(compiler, InvocationTestSupport.document(
                "cleanup-chain", "1", tryNode("guard", componentNode("body", "noop"),
                        null, List.of(), null, cleanup), List.of(), limitsWithTimeout(timeoutMs))),
                Map.of(), options());
    }

    private static final class MutableClock extends Clock {
        private Instant instant;

        private MutableClock(Instant instant) {
            this.instant = instant;
        }

        void advance(Duration duration) {
            instant = instant.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
