/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.budget.CancellationSource;
import com.yicore.runtime.budget.CancellationToken;
import com.yicore.runtime.budget.Deadline;
import com.yicore.runtime.budget.ExecutionBudget;
import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.compile.CompiledNode;
import com.yicore.runtime.compile.DefaultRuntimeCompiler;
import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.component.VoidResult;
import com.yicore.runtime.context.ContextMergeStrategyRegistry;
import com.yicore.runtime.context.DefaultExecutionContext;
import com.yicore.runtime.error.ErrorCategory;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.error.ExecutionError;
import com.yicore.runtime.error.RuntimeFailure;
import com.yicore.runtime.ir.ExecutionLimits;
import com.yicore.runtime.ir.NodeDefinition;
import com.yicore.runtime.ir.NodeType;
import com.yicore.runtime.trace.TraceEventType;
import com.yicore.runtime.trace.TraceSink;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static com.yicore.runtime.execute.ResilienceTestSupport.tryNode;
import static com.yicore.runtime.execute.WhenTestSupport.action;
import static com.yicore.runtime.execute.WhenTestSupport.await;
import static com.yicore.runtime.execute.WhenTestSupport.awaitCancellation;
import static com.yicore.runtime.execute.WhenTestSupport.compile;
import static com.yicore.runtime.execute.WhenTestSupport.componentNode;
import static com.yicore.runtime.execute.WhenTestSupport.limitsWithParallelism;
import static com.yicore.runtime.execute.WhenTestSupport.options;
import static com.yicore.runtime.execute.WhenTestSupport.registry;
import static com.yicore.runtime.execute.WhenTestSupport.runtime;
import static com.yicore.runtime.execute.WhenTestSupport.thenNode;
import static com.yicore.runtime.execute.WhenTestSupport.whenNode;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WhenNestedTest {

    @ParameterizedTest
    @CsvSource({"FIRST_COMPLETED,false", "FIRST_COMPLETED,true", "ANY,false", "ANY,true"})
    void nestedRaceLetsLaterFastBranchWin(String mode, boolean fixedExecutor) throws Exception {
        CountDownLatch slowStarted = new CountDownLatch(1);
        CountDownLatch fastStarted = new CountDownLatch(1);
        AtomicBoolean cancellationObserved = new AtomicBoolean();
        CancellationSource cancellation = new CancellationSource();
        MutableComponentRegistry components = registry(
                action("slow", request -> {
                    request.vars().set("output.loser", true);
                    slowStarted.countDown();
                    try {
                        awaitCancellation(request.cancellation(), "slow-node");
                    } finally {
                        cancellationObserved.set(request.cancellation().isCancelled());
                    }
                    return VoidResult.INSTANCE;
                }),
                action("fast", request -> {
                    await(slowStarted);
                    request.vars().set("output.winner", "fast");
                    fastStarted.countDown();
                    return VoidResult.INSTANCE;
                })
        );
        ExecutorService caller = Executors.newVirtualThreadPerTaskExecutor();
        ExecutorService branches = fixedExecutor ? Executors.newSingleThreadExecutor() : null;
        try {
            Future<ExecutionResult> execution = caller.submit(() -> runtime(components).execute(
                    compile(components, whenNode("outer", "ALL", "WAIT_ALL",
                                    whenNode("inner", mode, "WAIT_ALL",
                                            componentNode("slow-node", "slow"),
                                            componentNode("fast-node", "fast"))),
                            List.of(), limitsWithParallelism(2)),
                    Map.of(), options(branches, event -> { }, cancellation)));

            await(slowStarted);
            assertTrue(fastStarted.await(2, TimeUnit.SECONDS),
                    "nested fast branch must start while the first branch is still waiting");
            ExecutionResult result = execution.get(2, TimeUnit.SECONDS);
            assertEquals(ExecutionStatus.SUCCEEDED, result.status());
            assertEquals(Map.of("winner", "fast"), result.output());
            assertTrue(cancellationObserved.get());
            if (branches != null) {
                assertFalse(branches.isShutdown());
            }
        } finally {
            cancellation.cancel("test cleanup");
            caller.shutdownNow();
            assertTrue(caller.awaitTermination(5, TimeUnit.SECONDS));
            if (branches != null) {
                branches.shutdownNow();
                assertTrue(branches.awaitTermination(5, TimeUnit.SECONDS));
            }
        }
    }

    @Test
    void nestedAllMakesProgressWhenParentsOccupyEverySlotAndExecutorThread() throws Exception {
        CountDownLatch bothParentsStarted = new CountDownLatch(2);
        CountDownLatch firstLeavesStarted = new CountDownLatch(2);
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maximum = new AtomicInteger();
        MutableComponentRegistry components = registry(
                action("gate", request -> {
                    bothParentsStarted.countDown();
                    await(bothParentsStarted);
                    return VoidResult.INSTANCE;
                }),
                action("leaf", request -> {
                    int running = active.incrementAndGet();
                    maximum.accumulateAndGet(running, Math::max);
                    try {
                        firstLeavesStarted.countDown();
                        await(firstLeavesStarted);
                        request.vars().set("output." + request.nodeId(), true);
                        return VoidResult.INSTANCE;
                    } finally {
                        active.decrementAndGet();
                    }
                })
        );
        CancellationSource cancellation = new CancellationSource();
        ExecutorService branches = Executors.newFixedThreadPool(2);
        ExecutorService caller = Executors.newVirtualThreadPerTaskExecutor();
        try {
            Future<ExecutionResult> execution = caller.submit(() -> runtime(components).execute(
                    compile(components, whenNode("outer", "ALL", "WAIT_ALL",
                                    thenNode("left", componentNode("left-gate", "gate"),
                                            whenNode("inner-left", "ALL", "WAIT_ALL",
                                                    componentNode("left-one", "leaf"),
                                                    componentNode("left-two", "leaf"))),
                                    thenNode("right", componentNode("right-gate", "gate"),
                                            whenNode("inner-right", "ALL", "WAIT_ALL",
                                                    componentNode("right-one", "leaf"),
                                                    componentNode("right-two", "leaf")))),
                            List.of(), limitsWithParallelism(2)),
                    Map.of(), options(branches, event -> { }, cancellation)));

            ExecutionResult result = execution.get(5, TimeUnit.SECONDS);
            assertEquals(ExecutionStatus.SUCCEEDED, result.status());
            assertEquals(Map.of("left-one", true, "left-two", true,
                    "right-one", true, "right-two", true), result.output());
            assertEquals(2, maximum.get());
            assertEquals(0, active.get());
            assertFalse(branches.isShutdown());
        } finally {
            cancellation.cancel("test cleanup");
            caller.shutdownNow();
            branches.shutdownNow();
            assertTrue(caller.awaitTermination(5, TimeUnit.SECONDS));
            assertTrue(branches.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void deeplyNestedAllHonorsOneSlotAndResumesParentContinuations() throws Exception {
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maximum = new AtomicInteger();
        AtomicInteger completed = new AtomicInteger();
        MutableComponentRegistry components = registry(action("leaf", request -> {
            int running = active.incrementAndGet();
            maximum.accumulateAndGet(running, Math::max);
            try {
                completed.incrementAndGet();
                return VoidResult.INSTANCE;
            } finally {
                active.decrementAndGet();
            }
        }));
        NodeDefinition left = thenNode("left",
                whenNode("middle", "ALL", "WAIT_ALL",
                        whenNode("deep", "ALL", "WAIT_ALL",
                                componentNode("one", "leaf"), componentNode("two", "leaf")),
                        componentNode("three", "leaf")), componentNode("after-left", "leaf"));
        CancellationSource cancellation = new CancellationSource();
        ExecutorService branches = Executors.newSingleThreadExecutor();
        ExecutorService caller = Executors.newVirtualThreadPerTaskExecutor();
        try {
            Future<ExecutionResult> execution = caller.submit(() -> runtime(components).execute(
                    compile(components, whenNode("outer", "ALL", "WAIT_ALL",
                                    left, componentNode("right", "leaf")),
                            List.of(), limitsWithParallelism(1)),
                    Map.of(), options(branches, event -> { }, cancellation)));
            assertEquals(ExecutionStatus.SUCCEEDED, execution.get(5, TimeUnit.SECONDS).status());
            assertEquals(5, completed.get());
            assertEquals(1, maximum.get());
        } finally {
            cancellation.cancel("test cleanup");
            caller.shutdownNow();
            branches.shutdownNow();
            assertTrue(caller.awaitTermination(5, TimeUnit.SECONDS));
            assertTrue(branches.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @ParameterizedTest
    @CsvSource({"false,false", "false,true", "true,false", "true,true"})
    void suspendedParentStillRunsFinallyWithASingleThreadExecutor(boolean expire, boolean nestedCleanup)
            throws Exception {
        CancellationSource cancellation = new CancellationSource();
        WhenTestSupport.MutableClock clock = new WhenTestSupport.MutableClock();
        AtomicBoolean cleaned = new AtomicBoolean();
        MutableComponentRegistry components = registry(
                action("cancel", request -> {
                    if (expire) {
                        clock.advance(Duration.ofMillis(limitsWithParallelism(1).timeoutMs()));
                        request.deadline().throwIfExpired("cancel-node");
                    } else {
                        cancellation.cancel("caller cancelled");
                        request.cancellation().throwIfCancelled("cancel-node");
                    }
                    return VoidResult.INSTANCE;
                }),
                action("cleanup", request -> {
                    cleaned.set(true);
                    return VoidResult.INSTANCE;
                })
        );
        ExecutorService branches = Executors.newSingleThreadExecutor();
        ExecutorService caller = Executors.newVirtualThreadPerTaskExecutor();
        NodeDefinition cleanup = componentNode("finally-node", "cleanup");
        if (nestedCleanup) {
            cleanup = whenNode("cleanup-when", "ALL", "WAIT_ALL", cleanup);
        }
        NodeDefinition root = whenNode("outer", "ALL", "WAIT_ALL",
                tryNode("guard", whenNode("inner", "ALL", "WAIT_ALL",
                                componentNode("cancel-node", "cancel")),
                        null, List.of(), null, cleanup));
        try {
            Future<ExecutionResult> execution = caller.submit(() -> runtime(components).execute(
                    compile(components, root, List.of(), limitsWithParallelism(1)),
                    Map.of(), new ExecutionOptions(null, event -> { }, cancellation, clock, branches, null)));
            ExecutionResult result = execution.get(2, TimeUnit.SECONDS);
            assertEquals(expire ? ExecutionStatus.TIMED_OUT : ExecutionStatus.CANCELLED, result.status());
            assertEquals(expire ? ErrorCodes.RUNTIME_TIMEOUT : ErrorCodes.RUNTIME_CANCELLED, result.error().code());
            assertTrue(cleaned.get(), "finally must run even though the parent permit could not resume");
            assertFalse(branches.isShutdown());
        } finally {
            cancellation.cancel("test cleanup");
            caller.shutdownNow();
            branches.shutdownNow();
            assertTrue(caller.awaitTermination(5, TimeUnit.SECONDS));
            assertTrue(branches.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"success", "failure", "halt"})
    void nestedCompletionRestoresThePermitBeforeReturningToItsParent(String outcome) throws Exception {
        MutableComponentRegistry components = registry(action("noop", request -> VoidResult.INSTANCE));
        CompiledChain chain = compile(components, whenNode("inner", "ALL", "WAIT_ALL",
                componentNode("leaf", "noop")), List.of(), limitsWithParallelism(1));
        ExecutionOptions options = ExecutionOptions.defaults();
        NodeExecutionContext context = context(chain, components, options, TraceSink.noop());
        RuntimeFailure failure = new RuntimeFailure(new ExecutionError(
                ErrorCodes.COMPONENT_FAILED, "failed", "leaf", null, ErrorCategory.COMPONENT,
                false, Map.of(), List.of()));
        WhenNodeExecutor handler = new WhenNodeExecutor((node, branch) -> {
            assertTrue(branch.budget().currentThreadHoldsParallelSlot());
            return switch (outcome) {
                case "failure" -> throw failure;
                case "halt" -> throw new HaltSignal(true, "leaf", "stop");
                default -> null;
            };
        }, ContextMergeStrategyRegistry.empty());

        try (AutoCloseable ignored = context.budget().acquireParallelPermit("outer")) {
            switch (outcome) {
                case "failure" -> assertEquals(ErrorCodes.COMPONENT_FAILED,
                        assertThrows(RuntimeFailure.class, () -> handler.execute(chain.root(), context, 1)).code());
                case "halt" -> assertThrows(HaltSignal.class, () -> handler.execute(chain.root(), context, 1));
                default -> handler.execute(chain.root(), context, 1);
            }
            assertTrue(context.budget().currentThreadHoldsParallelSlot());
            assertEquals(0, context.budget().availableParallelPermits());
        }
        assertEquals(1, context.budget().availableParallelPermits());
        assertFalse(context.budget().currentThreadOwnsParallelPermit());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void cancelledOrExpiredParentReturnsWhileChildStillOccupiesItsSlot(boolean expire) throws Exception {
        CountDownLatch childStarted = new CountDownLatch(1);
        CountDownLatch releaseChild = new CountDownLatch(1);
        CountDownLatch childFinished = new CountDownLatch(1);
        MutableComponentRegistry components = registry(action("noop", request -> VoidResult.INSTANCE));
        CompiledChain chain = compile(components, whenNode("inner", "ALL", "WAIT_ALL",
                componentNode("leaf", "noop")), List.of(), limitsWithParallelism(1));
        WhenTestSupport.MutableClock clock = new WhenTestSupport.MutableClock();
        CancellationSource cancellation = new CancellationSource();
        ExecutionOptions options = new ExecutionOptions(null, TraceSink.noop(), cancellation, clock, null, null);
        NodeExecutionContext context = context(chain, components, options, event -> {
            if (event.type() == TraceEventType.BRANCH_FINISHED) {
                childFinished.countDown();
            }
        });
        WhenNodeExecutor handler = new WhenNodeExecutor((node, branch) -> {
            childStarted.countDown();
            while (releaseChild.getCount() != 0) {
                try {
                    releaseChild.await();
                } catch (InterruptedException ignored) {
                    // Model an external call that has not completed when its branch is cancelled.
                }
            }
            return null;
        }, ContextMergeStrategyRegistry.empty());
        ExecutorService caller = Executors.newVirtualThreadPerTaskExecutor();
        try {
            Future<RuntimeFailure> execution = caller.submit(() -> {
                try (AutoCloseable ignored = context.budget().acquireParallelPermit("outer")) {
                    RuntimeFailure failure = assertThrows(RuntimeFailure.class,
                            () -> handler.execute(chain.root(), context, 1));
                    assertFalse(context.budget().currentThreadHoldsParallelSlot());
                    assertTrue(context.budget().currentThreadOwnsParallelPermit());
                    return failure;
                }
            });
            await(childStarted);
            if (expire) {
                clock.advance(Duration.ofMillis(chain.limits().timeoutMs()));
            } else {
                cancellation.cancel("caller cancelled");
            }
            RuntimeFailure failure = execution.get(2, TimeUnit.SECONDS);
            assertEquals(expire ? ErrorCodes.RUNTIME_TIMEOUT : ErrorCodes.RUNTIME_CANCELLED, failure.code());
            assertEquals(0, context.budget().availableParallelPermits(),
                    "closing a suspended parent must not release the child's permit");
        } finally {
            releaseChild.countDown();
            await(childFinished);
            caller.shutdownNow();
            assertTrue(caller.awaitTermination(5, TimeUnit.SECONDS));
        }
        assertEquals(1, context.budget().availableParallelPermits());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void finallyRestoresASuspendedPermitBeforeCallingCleanup(boolean releaseChild) throws Exception {
        CountDownLatch childStarted = new CountDownLatch(1);
        CountDownLatch childRelease = new CountDownLatch(1);
        CountDownLatch childFinished = new CountDownLatch(1);
        CountDownLatch cleanupStarted = new CountDownLatch(1);
        MutableComponentRegistry components = registry(
                action("noop", request -> VoidResult.INSTANCE),
                action("cleanup", request -> {
                    cleanupStarted.countDown();
                    return VoidResult.INSTANCE;
                }));
        ExecutionLimits defaults = limitsWithParallelism(1);
        ExecutionLimits limits = new ExecutionLimits(releaseChild ? defaults.timeoutMs() : 100,
                defaults.maxIterations(), 1, defaults.maxDepth(),
                defaults.maxNodeExecutions(), defaults.maxContextBytes());
        CompiledChain chain = compile(components,
                tryNode("guard", whenNode("inner", "ALL", "WAIT_ALL", componentNode("leaf", "noop")),
                        null, List.of(), null, componentNode("finally-node", "cleanup")), List.of(), limits);
        CancellationSource cancellation = new CancellationSource();
        ExecutionOptions options = new ExecutionOptions(null, TraceSink.noop(), cancellation,
                new WhenTestSupport.MutableClock(), null, null);
        NodeExecutionContext context = context(chain, components, options, event -> {
            if (event.type() == TraceEventType.BRANCH_FINISHED) {
                childFinished.countDown();
            }
        });
        AtomicReference<TreeChainRuntime> runtimeRef = new AtomicReference<>();
        NodeExecutor executor = (node, execution) -> runtimeRef.get().executeNodeForTest(node, execution);
        RuntimeNodeHandler componentHandler = new RuntimeNodeHandler() {
            @Override
            public Set<NodeType> types() {
                return Set.of(NodeType.COMPONENT);
            }

            @Override
            public Object execute(CompiledNode node, NodeExecutionContext execution, int attempt) {
                if (!"leaf".equals(node.sourceNodeId())) {
                    return new ComponentNodeExecutor().execute(node, execution, attempt);
                }
                childStarted.countDown();
                while (childRelease.getCount() != 0) {
                    try {
                        childRelease.await();
                    } catch (InterruptedException ignored) {
                        // The branch's call still occupies its permit after cancellation.
                    }
                }
                return null;
            }
        };
        TreeChainRuntime runtime = new TreeChainRuntime(
                new DefaultRuntimeCompiler(components, (code, version) -> null), components,
                null, () -> "nested-cleanup", ContextMergeStrategyRegistry.empty(),
                new RuntimeNodeHandlerRegistry(List.of(
                        new ThenNodeHandler(executor),
                        new ControlFlowNodeExecutor(executor),
                        new InvocationNodeExecutor(executor),
                        new ControlSignalNodeHandler(),
                        new WhenNodeExecutor(executor, ContextMergeStrategyRegistry.empty()),
                        new TryNodeHandler(executor), componentHandler)));
        runtimeRef.set(runtime);
        ExecutorService caller = Executors.newVirtualThreadPerTaskExecutor();
        try {
            Future<RuntimeFailure> execution = caller.submit(() -> {
                try (AutoCloseable ignored = context.budget().acquireParallelPermit("outer")) {
                    return assertThrows(RuntimeFailure.class,
                            () -> runtime.executeNodeForTest(chain.root(), context));
                }
            });
            await(childStarted);
            cancellation.cancel("caller cancelled");
            assertFalse(cleanupStarted.await(750, TimeUnit.MILLISECONDS),
                    "finally must not run while the cancelled child still occupies the only slot");
            if (releaseChild) {
                childRelease.countDown();
                RuntimeFailure failure = execution.get(2, TimeUnit.SECONDS);
                assertEquals(ErrorCodes.RUNTIME_CANCELLED, failure.code());
                await(cleanupStarted);
            } else {
                RuntimeFailure failure = execution.get(2, TimeUnit.SECONDS);
                assertEquals(ErrorCodes.RUNTIME_CANCELLED, failure.code());
                assertEquals(ErrorCodes.RUNTIME_TIMEOUT, failure.error().suppressedErrors().getFirst().code());
                assertEquals("finally-node", failure.error().suppressedErrors().getFirst().nodeId());
                assertEquals(0, context.budget().availableParallelPermits());
            }
        } finally {
            childRelease.countDown();
            await(childFinished);
            caller.shutdownNow();
            assertTrue(caller.awaitTermination(5, TimeUnit.SECONDS));
        }
        assertEquals(1, context.budget().availableParallelPermits());
    }

    @Test
    void cancellationDrainIsSharedAcrossAllBranchCompletions() throws Exception {
        CountDownLatch childrenStarted = new CountDownLatch(3);
        CountDownLatch cancellationObserved = new CountDownLatch(1);
        CountDownLatch executionFinished = new CountDownLatch(1);
        CountDownLatch childrenFinished = new CountDownLatch(3);
        CountDownLatch firstFinished = new CountDownLatch(1);
        CountDownLatch secondFinished = new CountDownLatch(1);
        Map<String, CountDownLatch> releases = Map.of(
                "first", new CountDownLatch(1), "second", new CountDownLatch(1), "last", new CountDownLatch(1));
        MutableComponentRegistry components = registry(action("noop", request -> VoidResult.INSTANCE));
        CompiledChain chain = compile(components, whenNode("inner", "ALL", "WAIT_ALL",
                        componentNode("first", "noop"), componentNode("second", "noop"),
                        componentNode("last", "noop")), List.of(), limitsWithParallelism(3));
        CancellationSource cancellation = new CancellationSource();
        CancellationToken token = new CancellationToken() {
            @Override
            public boolean isCancelled() {
                boolean cancelled = cancellation.token().isCancelled();
                if (cancelled) {
                    cancellationObserved.countDown();
                }
                return cancelled;
            }

            @Override
            public String reason() {
                return cancellation.token().reason();
            }

            @Override
            public void throwIfCancelled(String nodeId) {
                cancellation.token().throwIfCancelled(nodeId);
            }
        };
        ExecutionOptions options = new ExecutionOptions(null, TraceSink.noop(), cancellation,
                new WhenTestSupport.MutableClock(), null, null);
        NodeExecutionContext context = context(chain, components, options, event -> {
            if (event.type() == TraceEventType.BRANCH_FINISHED) {
                childrenFinished.countDown();
                if ("first".equals(event.details().get("branchNodeId"))) {
                    firstFinished.countDown();
                } else if ("second".equals(event.details().get("branchNodeId"))) {
                    secondFinished.countDown();
                }
            }
        }, token);
        WhenNodeExecutor handler = new WhenNodeExecutor((node, branch) -> {
            childrenStarted.countDown();
            CountDownLatch release = releases.get(node.sourceNodeId());
            while (release.getCount() != 0) {
                try {
                    release.await();
                } catch (InterruptedException ignored) {
                    // Keep incomplete branches alive until the test releases each one.
                }
            }
            return null;
        }, ContextMergeStrategyRegistry.empty());
        ExecutorService caller = Executors.newVirtualThreadPerTaskExecutor();
        try {
            Future<RuntimeFailure> execution = caller.submit(() -> {
                try (AutoCloseable ignored = context.budget().acquireParallelPermit("outer")) {
                    return assertThrows(RuntimeFailure.class, () -> handler.execute(chain.root(), context, 1));
                } finally {
                    executionFinished.countDown();
                }
            });
            await(childrenStarted);
            cancellation.cancel("caller cancelled");
            await(cancellationObserved);
            executionFinished.await(150, TimeUnit.MILLISECONDS);
            releases.get("first").countDown();
            await(firstFinished);
            executionFinished.await(150, TimeUnit.MILLISECONDS);
            releases.get("second").countDown();
            await(secondFinished);

            assertTrue(executionFinished.await(100, TimeUnit.MILLISECONDS),
                    "branch completions must not restart the WHEN-wide 250ms cancellation grace period");
            assertEquals(ErrorCodes.RUNTIME_CANCELLED, execution.get(1, TimeUnit.SECONDS).code());
            assertEquals(2, context.budget().availableParallelPermits());
        } finally {
            releases.values().forEach(CountDownLatch::countDown);
            await(childrenFinished);
            caller.shutdownNow();
            assertTrue(caller.awaitTermination(5, TimeUnit.SECONDS));
        }
        assertEquals(3, context.budget().availableParallelPermits());
    }

    private static NodeExecutionContext context(
            CompiledChain chain, MutableComponentRegistry components, ExecutionOptions options, TraceSink traceSink
    ) {
        return context(chain, components, options, traceSink, options.cancellationToken());
    }

    private static NodeExecutionContext context(
            CompiledChain chain, MutableComponentRegistry components, ExecutionOptions options,
            TraceSink traceSink, CancellationToken cancellation
    ) {
        ExecutionBudget budget = new ExecutionBudget(chain.limits());
        return new NodeExecutionContext(
                "nested-execution", chain, new DefaultExecutionContext(Map.of(), Map.of(), Map.of()),
                budget, budget.rootPath(), options, traceSink, components, null,
                cancellation, Deadline.after(
                        Duration.ofMillis(chain.limits().timeoutMs()), options.clock()));
    }
}
