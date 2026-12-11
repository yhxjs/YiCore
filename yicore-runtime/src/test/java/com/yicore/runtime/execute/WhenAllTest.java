/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.budget.CancellationSource;
import com.yicore.runtime.budget.CancellationToken;
import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.component.VoidResult;
import com.yicore.runtime.error.ErrorCategory;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.ir.ExecutionLimits;
import com.yicore.runtime.trace.TraceEvent;
import com.yicore.runtime.trace.TraceEventType;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static com.yicore.runtime.execute.WhenTestSupport.action;
import static com.yicore.runtime.execute.WhenTestSupport.await;
import static com.yicore.runtime.execute.WhenTestSupport.awaitCancellation;
import static com.yicore.runtime.execute.WhenTestSupport.compile;
import static com.yicore.runtime.execute.WhenTestSupport.componentNode;
import static com.yicore.runtime.execute.WhenTestSupport.limitsWithParallelism;
import static com.yicore.runtime.execute.WhenTestSupport.options;
import static com.yicore.runtime.execute.WhenTestSupport.registry;
import static com.yicore.runtime.execute.WhenTestSupport.runtime;
import static com.yicore.runtime.execute.WhenTestSupport.whenNode;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

class WhenAllTest {

    @Test
    void allRunsBranchesConcurrentlyAndMergesNonConflictingPatches() {
        CountDownLatch bothStarted = new CountDownLatch(2);
        MutableComponentRegistry components = registry(
                action("left", Set.of("output.left"), request -> {
                    bothStarted.countDown();
                    await(bothStarted);
                    request.vars().set("output.left", "L");
                    return VoidResult.INSTANCE;
                }),
                action("right", Set.of("output.right"), request -> {
                    bothStarted.countDown();
                    await(bothStarted);
                    request.vars().set("output.right", "R");
                    return VoidResult.INSTANCE;
                })
        );
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult result = runtime.execute(
                compile(components, whenNode("parallel", "ALL", "WAIT_ALL",
                        componentNode("left-node", "left"), componentNode("right-node", "right"))),
                Map.of(),
                options()
        );

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(Map.of("left", "L", "right", "R"), result.output());
    }

    @Test
    void waitAllUsesFirstIrOrderFailureAndSuppressesLaterError() {
        CountDownLatch secondFailed = new CountDownLatch(1);
        MutableComponentRegistry components = registry(
                action("first-fail", request -> {
                    await(secondFailed);
                    throw new IllegalStateException("first private failure");
                }),
                action("second-fail", request -> {
                    throw new IllegalArgumentException("second private failure");
                })
        );
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult result = runtime.execute(
                compile(components, whenNode("parallel", "ALL", "WAIT_ALL",
                        componentNode("first-node", "first-fail"), componentNode("second-node", "second-fail"))),
                Map.of(),
                options(null, event -> {
                    if (event.type() == TraceEventType.NODE_FAILED && "second-node".equals(event.nodeId())) {
                        secondFailed.countDown();
                    }
                }, new CancellationSource())
        );

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.COMPONENT_FAILED, result.error().code());
        assertEquals("first-node", result.error().nodeId());
        assertEquals(1, result.error().suppressedErrors().size());
        assertEquals("second-node", result.error().suppressedErrors().getFirst().nodeId());
    }

    @Test
    void failFastRequestsSiblingCancellation() {
        CountDownLatch slowStarted = new CountDownLatch(1);
        AtomicReference<CancellationToken> slowToken = new AtomicReference<>();
        AtomicBoolean cancellationObserved = new AtomicBoolean();
        MutableComponentRegistry components = registry(
                action("slow", request -> {
                    slowToken.set(request.cancellation());
                    slowStarted.countDown();
                    try {
                        awaitCancellation(request.cancellation(), "slow-node");
                    } finally {
                        cancellationObserved.set(request.cancellation().isCancelled());
                    }
                    return VoidResult.INSTANCE;
                }),
                action("fail", request -> {
                    await(slowStarted);
                    throw new IllegalStateException("private");
                })
        );
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult result = runtime.execute(
                compile(components, whenNode("parallel", "ALL", "FAIL_FAST",
                        componentNode("slow-node", "slow"), componentNode("fail-node", "fail"))),
                Map.of(),
                options()
        );

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals("fail-node", result.error().nodeId());
        assertTrue(slowToken.get().isCancelled());
        assertTrue(cancellationObserved.get());
    }

    @Test
    void parallelismBudgetCapsActiveBranches() {
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maximum = new AtomicInteger();
        CountDownLatch firstPair = new CountDownLatch(2);
        MutableComponentRegistry components = registry(action("work", request -> {
            int current = active.incrementAndGet();
            maximum.accumulateAndGet(current, Math::max);
            firstPair.countDown();
            await(firstPair);
            active.decrementAndGet();
            return VoidResult.INSTANCE;
        }));
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult result = runtime.execute(
                compile(components, whenNode("parallel", "ALL", "WAIT_ALL",
                                componentNode("one", "work"), componentNode("two", "work"),
                                componentNode("three", "work"), componentNode("four", "work")),
                        List.of(), limitsWithParallelism(2)),
                Map.of(),
                options()
        );

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(2, maximum.get());
    }

    @Test
    void providedExecutorIsUsedForBranchDispatchButNeverClosed() {
        AtomicInteger dispatched = new AtomicInteger();
        ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
            dispatched.incrementAndGet();
            return Thread.ofPlatform().name("provided-when-executor").unstarted(runnable);
        });
        try {
            MutableComponentRegistry components = registry(action("observe", request ->
                    VoidResult.INSTANCE));
            TreeChainRuntime runtime = runtime(components);

            ExecutionResult result = runtime.execute(
                    compile(components, whenNode("parallel", "ALL", "WAIT_ALL",
                            componentNode("observe-node", "observe"))),
                    Map.of(),
                    options(executor, event -> { }, new CancellationSource())
            );

            assertEquals(ExecutionStatus.SUCCEEDED, result.status());
            assertEquals(1, dispatched.get());
            assertFalse(executor.isShutdown());
        } finally {
            executor.close();
        }
    }

    @Test
    void defaultExecutorRunsBranchesOnVirtualThreads() {
        AtomicBoolean virtual = new AtomicBoolean();
        MutableComponentRegistry components = registry(action("observe", request -> {
            virtual.set(Thread.currentThread().isVirtual());
            return VoidResult.INSTANCE;
        }));
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult result = runtime.execute(
                compile(components, whenNode("parallel", "ALL", "WAIT_ALL",
                        componentNode("observe-node", "observe"))),
                Map.of(),
                options()
        );

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertTrue(virtual.get());
    }

    @Test
    void nestedWhenDoesNotDeadlockWhenParentBranchesOccupyAllParallelSlots() {
        MutableComponentRegistry components = registry(action("noop", request -> VoidResult.INSTANCE));
        TreeChainRuntime runtime = runtime(components);

        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
            ExecutionResult result = runtime.execute(
                    compile(components, whenNode("outer", "ALL", "WAIT_ALL",
                                    whenNode("inner-left", "ALL", "WAIT_ALL",
                                            componentNode("left-node", "noop")),
                                    whenNode("inner-right", "ALL", "WAIT_ALL",
                                            componentNode("right-node", "noop"))),
                            List.of(), limitsWithParallelism(2)),
                    Map.of(),
                    options()
            );
            assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        });
    }

    @Test
    void fatalBranchErrorFailsNodeWithoutWaitingForDeadline() {
        long timeoutMs = 5_000L;
        ConcurrentLinkedQueue<TraceEvent> events = new ConcurrentLinkedQueue<>();
        MutableComponentRegistry components = registry(
                action("boom", request -> {
                    throw new StackOverflowError("branch overflow");
                }),
                action("ok", request -> VoidResult.INSTANCE)
        );
        TreeChainRuntime runtime = runtime(components);
        long startedNanos = System.nanoTime();

        ExecutionResult result = runtime.execute(
                compile(components, whenNode("parallel", "ALL", "WAIT_ALL",
                                componentNode("boom-node", "boom"),
                                componentNode("ok-node", "ok")),
                        List.of(), new ExecutionLimits(
                                timeoutMs, 1_000, 16, 32, 10_000, 10L * 1024 * 1024)),
                Map.of(),
                new ExecutionOptions(
                        null,
                        events::add, new CancellationSource(), Clock.systemUTC(), null, null)
        );

        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos);
        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.RUNTIME_INTERNAL, result.error().code());
        assertEquals("boom-node", result.error().nodeId());
        assertEquals(ErrorCategory.INTERNAL, result.error().category());
        assertTrue(elapsedMs < timeoutMs / 2,
                "WHEN node waited " + elapsedMs + "ms, close to the deadline");
        assertTrue(events.stream().anyMatch(event ->
                        event.type() == TraceEventType.BRANCH_FINISHED
                                && "boom-node".equals(event.details().get("branchNodeId"))
                                && event.error() != null),
                "fatal branch escape must be recorded as a branch failure");
    }
}
