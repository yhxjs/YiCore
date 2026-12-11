/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.budget;

import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.error.RuntimeFailure;
import com.yicore.runtime.ir.ExecutionLimits;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Modifier;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExecutionBudgetTest {

    @Test
    void componentScopesCountAgainstAncestorsAndTightenIndependentLimits() {
        var root = new ExecutionBudget(limits(1000, 3, 4, 10, 3, 2000));
        var first = root.componentScope(limits(500, 1, 1, 5, 2, 1000));
        first.consumeNode("one"); first.consumeNode("two");
        assertEquals(ErrorCodes.RUNTIME_NODE_LIMIT, assertThrows(RuntimeFailure.class, () -> first.consumeNode("three")).code());
        assertEquals(3, root.nodeExecutions());
        var second = root.componentScope(ExecutionLimits.defaults());
        assertEquals(ErrorCodes.RUNTIME_NODE_LIMIT, assertThrows(RuntimeFailure.class, () -> second.consumeNode("four")).code());
        first.consumeIteration("loop");
        assertEquals(ErrorCodes.RUNTIME_LOOP_LIMIT, assertThrows(RuntimeFailure.class, () -> first.consumeIteration("loop")).code());
        assertEquals(ErrorCodes.RUNTIME_CONTEXT_LIMIT, assertThrows(RuntimeFailure.class, () -> first.checkContextSize(1001, "context")).code());
    }

    @Test
    void nestedComponentPermitsSuspendAndResumeTheWholeHierarchy() throws Exception {
        var root = new ExecutionBudget(limits(1000, 100, 1, 10, 100, 10000));
        var child = root.componentScope(ExecutionLimits.defaults());
        try (var outer = root.acquireParallelPermit("outer")) {
            assertTrue(child.currentThreadOwnsParallelPermit());
            try (var suspended = child.suspendParallelPermits("nested", null, null)) {
                try (var inner = child.acquireParallelPermit("inner")) {
                    assertEquals(0, root.availableParallelPermits());
                    assertEquals(0, child.availableParallelPermits());
                }
            }
            assertEquals(0, root.availableParallelPermits());
            assertEquals(1, child.availableParallelPermits());
        }
        assertEquals(1, root.availableParallelPermits());
    }

    @Test
    void nodeExecutionLimitIsAtomicAndStableUnderConcurrency() throws Exception {
        ExecutionBudget budget = budget(limits(100, 100, 8, 10, 100, 1_000));
        ExecutorService executor = Executors.newFixedThreadPool(8);
        try {
            List<Future<Boolean>> futures = new ArrayList<>();
            for (int i = 0; i < 200; i++) {
                futures.add(executor.submit(() -> {
                    try {
                        budget.consumeNode("node-a");
                        return true;
                    } catch (RuntimeFailure failure) {
                        assertEquals(ErrorCodes.RUNTIME_NODE_LIMIT, failure.code());
                        return false;
                    }
                }));
            }

            long successes = 0;
            for (Future<Boolean> future : futures) {
                if (future.get(5, TimeUnit.SECONDS)) {
                    successes++;
                }
            }
            assertEquals(100, successes);
            assertEquals(100, budget.nodeExecutions());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void iterationLimitIsAtomicAndStableUnderConcurrency() throws Exception {
        ExecutionBudget budget = budget(limits(100, 75, 8, 10, 1_000, 1_000));
        ExecutorService executor = Executors.newFixedThreadPool(8);
        try {
            List<Future<Boolean>> futures = new ArrayList<>();
            for (int i = 0; i < 150; i++) {
                futures.add(executor.submit(() -> {
                    try {
                        budget.consumeIteration("loop-a");
                        return true;
                    } catch (RuntimeFailure failure) {
                        assertEquals(ErrorCodes.RUNTIME_LOOP_LIMIT, failure.code());
                        return false;
                    }
                }));
            }

            long successes = 0;
            for (Future<Boolean> future : futures) {
                if (future.get(5, TimeUnit.SECONDS)) {
                    successes++;
                }
            }
            assertEquals(75, successes);
            assertEquals(75, budget.iterations());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void depthGuardReleasesOnCloseAndException() throws Exception {
        ExecutionBudget budget = budget(limits(100, 100, 2, 1, 1_000, 1_000));
        BudgetPath path = budget.rootPath();

        try (AutoCloseable ignored = path.enterDepth("chain-a")) {
            RuntimeFailure failure = assertThrows(RuntimeFailure.class,
                    () -> path.enterDepth("chain-b"));
            assertEquals(ErrorCodes.RUNTIME_DEPTH_LIMIT, failure.code());
            assertEquals(1, path.currentDepth());
        }
        assertEquals(0, path.currentDepth());

        assertThrows(IllegalStateException.class, () -> {
            try (AutoCloseable ignored = path.enterDepth("chain-a")) {
                throw new IllegalStateException("body failed");
            }
        });
        assertEquals(0, path.currentDepth());
        try (AutoCloseable ignored = path.enterDepth("chain-c")) {
            assertEquals(1, path.currentDepth());
        }
    }

    @Test
    void childPathInheritsDepthAcrossExecutorThreads() throws Exception {
        ExecutionBudget budget = budget(limits(100, 100, 2, 1, 1_000, 1_000));
        BudgetPath parent = budget.rootPath();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try (AutoCloseable ignored = parent.enterDepth("parent")) {
            BudgetPath child = parent.fork();

            RuntimeFailure failure = executor.submit(() -> assertThrows(RuntimeFailure.class,
                    () -> child.enterDepth("child"))).get(5, TimeUnit.SECONDS);

            assertEquals(ErrorCodes.RUNTIME_DEPTH_LIMIT, failure.code());
            assertEquals(1, child.currentDepth());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void siblingPathsHaveIndependentDepthAfterFork() throws Exception {
        ExecutionBudget budget = budget(limits(100, 100, 2, 3, 1_000, 1_000));
        BudgetPath parent = budget.rootPath();
        try (AutoCloseable ignored = parent.enterDepth("parent")) {
            BudgetPath first = parent.fork();
            BudgetPath second = parent.fork();

            try (AutoCloseable firstGuard = first.enterDepth("first")) {
                assertEquals(2, first.currentDepth());
                assertEquals(1, second.currentDepth());
                try (AutoCloseable secondGuard = second.enterDepth("second")) {
                    assertEquals(2, first.currentDepth());
                    assertEquals(2, second.currentDepth());
                }
                assertEquals(2, first.currentDepth());
                assertEquals(1, second.currentDepth());
            }
        }
    }

    @Test
    void depthLimitAppliesIndependentlyToConcurrentExecutionPaths() throws Exception {
        ExecutionBudget budget = budget(limits(100, 100, 2, 1, 1_000, 1_000));
        BudgetPath firstPath = budget.rootPath();
        BudgetPath secondPath = budget.rootPath();
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch bothEntered = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            List<Future<Boolean>> futures = List.of(
                    executor.submit(() -> enterDepthConcurrently(firstPath, start, bothEntered, release)),
                    executor.submit(() -> enterDepthConcurrently(secondPath, start, bothEntered, release))
            );
            start.countDown();
            assertTrue(bothEntered.await(5, TimeUnit.SECONDS));
            release.countDown();
            assertTrue(futures.get(0).get(5, TimeUnit.SECONDS));
            assertTrue(futures.get(1).get(5, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void depthGuardMayCloseOnContinuationThreadWithoutLeaking() throws Exception {
        ExecutionBudget budget = budget(limits(100, 100, 2, 1, 1_000, 1_000));
        BudgetPath path = budget.rootPath();
        AutoCloseable guard = path.enterDepth("chain-a");
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            executor.submit(() -> {
                guard.close();
                return null;
            }).get(5, TimeUnit.SECONDS);
            guard.close();

            assertEquals(0, path.currentDepth());
            try (AutoCloseable ignored = path.enterDepth("chain-b")) {
                assertEquals(1, path.currentDepth());
            }
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void invalidOutOfOrderCloseDoesNotPoisonDepthGuard() throws Exception {
        ExecutionBudget budget = budget(limits(100, 100, 2, 2, 1_000, 1_000));
        BudgetPath path = budget.rootPath();
        AutoCloseable outer = path.enterDepth("outer");
        AutoCloseable inner = path.enterDepth("inner");

        assertThrows(IllegalStateException.class, outer::close);
        assertEquals(2, path.currentDepth());
        inner.close();
        outer.close();

        assertEquals(0, path.currentDepth());
        try (AutoCloseable ignored = path.enterDepth("reused")) {
            assertEquals(1, path.currentDepth());
        }
    }

    @Test
    void depthGuardCloseIsIdempotent() throws Exception {
        BudgetPath path = budget(limits(100, 100, 2, 1, 1_000, 1_000)).rootPath();
        AutoCloseable guard = path.enterDepth("chain-a");

        guard.close();
        guard.close();

        assertEquals(0, path.currentDepth());
    }

    @Test
    void parallelPermitBlocksUntilReleasedAndNeverLeaks() throws Exception {
        ExecutionBudget budget = budget(limits(100, 100, 1, 2, 1_000, 1_000));
        AutoCloseable first = budget.acquireParallelPermit("when-a");
        AtomicBoolean acquired = new AtomicBoolean();
        CountDownLatch started = new CountDownLatch(1);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<?> waiting = executor.submit(() -> {
                started.countDown();
                try (AutoCloseable ignored = budget.acquireParallelPermit("when-b")) {
                    acquired.set(true);
                } catch (Exception exception) {
                    throw new RuntimeException(exception);
                }
            });
            assertTrue(started.await(5, TimeUnit.SECONDS));
            assertFalse(acquired.get());

            first.close();
            waiting.get(5, TimeUnit.SECONDS);
            assertTrue(acquired.get());
            assertEquals(1, budget.availableParallelPermits());
        } finally {
            first.close();
            executor.shutdownNow();
        }
    }

    @Test
    void parallelPermitReleasesWhenBodyThrows() throws Exception {
        ExecutionBudget budget = budget(limits(100, 100, 1, 2, 1_000, 1_000));

        assertThrows(IllegalStateException.class, () -> {
            try (AutoCloseable ignored = budget.acquireParallelPermit("when-a")) {
                throw new IllegalStateException("body failed");
            }
        });

        assertEquals(1, budget.availableParallelPermits());
        try (AutoCloseable ignored = budget.acquireParallelPermit("when-b")) {
            assertEquals(0, budget.availableParallelPermits());
        }
    }

    @Test
    void interruptedParallelWaitProducesStableCancellationFailure() {
        ExecutionBudget budget = budget(limits(100, 100, 1, 2, 1_000, 1_000));
        Thread.currentThread().interrupt();
        try {
            RuntimeFailure failure = assertThrows(RuntimeFailure.class,
                    () -> budget.acquireParallelPermit("when-a"));
            assertEquals(ErrorCodes.RUNTIME_CANCELLED, failure.code());
            assertEquals("when-a", failure.error().nodeId());
            assertEquals(1, budget.availableParallelPermits());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void suspendedPermitsKeepTheirIdentityAndRestoreBeforeTheParentContinues() throws Exception {
        ExecutionBudget budget = budget(limits(100, 100, 2, 2, 1_000, 1_000));
        CancellationSource cancellation = new CancellationSource();
        AutoCloseable first = budget.acquireParallelPermit("outer");
        AutoCloseable second = budget.acquireParallelPermit("outer");
        AutoCloseable suspension = budget.suspendParallelPermits(
                "inner", cancellation.token(), Deadline.unlimited(Clock.systemUTC()));
        try {
            assertEquals(2, budget.availableParallelPermits());
            assertFalse(budget.currentThreadHoldsParallelSlot());
            assertTrue(budget.currentThreadOwnsParallelPermit());
            first.close();
            assertEquals(2, budget.availableParallelPermits());

            suspension.close();
            suspension.close();
            assertEquals(1, budget.availableParallelPermits());
            assertTrue(budget.currentThreadHoldsParallelSlot());
        } finally {
            first.close();
            second.close();
        }
        assertEquals(2, budget.availableParallelPermits());
        assertFalse(budget.currentThreadOwnsParallelPermit());
    }

    @Test
    void cancelledResumeDoesNotReleaseTheChildsSlotWhenTheParentHandleCloses() throws Exception {
        ExecutionBudget budget = budget(limits(100, 100, 1, 2, 1_000, 1_000));
        CancellationSource cancellation = new CancellationSource();
        AutoCloseable parent = budget.acquireParallelPermit("outer");
        AutoCloseable suspension = budget.suspendParallelPermits(
                "inner", cancellation.token(), Deadline.unlimited(Clock.systemUTC()));
        AutoCloseable child = budget.acquireParallelPermit("child");
        try {
            cancellation.cancel("cancel parent");
            RuntimeFailure failure = assertThrows(RuntimeFailure.class, suspension::close);
            assertEquals(ErrorCodes.RUNTIME_CANCELLED, failure.code());
            parent.close();
            parent.close();
            suspension.close();
            assertEquals(0, budget.availableParallelPermits());
        } finally {
            parent.close();
            child.close();
        }
        assertEquals(1, budget.availableParallelPermits());
        assertFalse(budget.currentThreadOwnsParallelPermit());
    }

    @Test
    void expiredResumeDoesNotWaitForAnOccupiedSlot() throws Exception {
        ExecutionBudget budget = budget(limits(100, 100, 1, 2, 1_000, 1_000));
        AutoCloseable parent = budget.acquireParallelPermit("outer");
        AutoCloseable suspension = budget.suspendParallelPermits(
                "inner", new CancellationSource().token(), Deadline.after(Duration.ZERO, Clock.systemUTC()));
        AutoCloseable child = budget.acquireParallelPermit("child");
        try {
            RuntimeFailure failure = assertThrows(RuntimeFailure.class, suspension::close);
            assertEquals(ErrorCodes.RUNTIME_TIMEOUT, failure.code());
            parent.close();
            assertEquals(0, budget.availableParallelPermits());
        } finally {
            parent.close();
            child.close();
        }
        assertEquals(1, budget.availableParallelPermits());
    }

    @Test
    void cancellationImmediatelyAfterAcquiringReturnsThePermit() {
        ExecutionBudget budget = budget(limits(100, 100, 1, 2, 1_000, 1_000));
        CancellationSource source = new CancellationSource();
        CancellationToken token = new CancellationToken() {
            private int checks;

            @Override
            public boolean isCancelled() {
                return source.token().isCancelled();
            }

            @Override
            public String reason() {
                return source.token().reason();
            }

            @Override
            public void throwIfCancelled(String nodeId) {
                if (++checks == 2) {
                    source.cancel("cancel after acquire");
                }
                source.token().throwIfCancelled(nodeId);
            }
        };
        RuntimeFailure failure = assertThrows(RuntimeFailure.class,
                () -> budget.acquireParallelPermit("inner", token, Deadline.unlimited(Clock.systemUTC())));
        assertEquals(ErrorCodes.RUNTIME_CANCELLED, failure.code());
        assertEquals(1, budget.availableParallelPermits());
        assertFalse(budget.currentThreadOwnsParallelPermit());
    }

    @Test
    void contextByteLimitRejectsOnlyOversizedValues() {
        ExecutionBudget budget = budget(limits(100, 100, 2, 2, 1_000, 10));

        budget.checkContextSize(10, "node-a");
        RuntimeFailure failure = assertThrows(RuntimeFailure.class,
                () -> budget.checkContextSize(11, "node-a"));

        assertEquals(ErrorCodes.RUNTIME_CONTEXT_LIMIT, failure.code());
        assertEquals(11L, failure.error().details().get("actualBytes"));
        assertEquals(10L, failure.error().details().get("limitBytes"));
        assertThrows(IllegalArgumentException.class, () -> budget.checkContextSize(-1, "node-a"));
    }

    @Test
    void validatesPositiveLimitsAndHardMaximums() {
        ExecutionLimits hard = ExecutionLimits.hardMax();
        assertThrows(IllegalArgumentException.class,
                () -> new ExecutionBudget(limits(0, 1, 1, 1, 1, 1), hard));
        assertThrows(IllegalArgumentException.class,
                () -> new ExecutionBudget(limits(1, 0, 1, 1, 1, 1), hard));
        assertThrows(IllegalArgumentException.class,
                () -> new ExecutionBudget(limits(1, 1, 0, 1, 1, 1), hard));
        assertThrows(IllegalArgumentException.class,
                () -> new ExecutionBudget(limits(1, 1, 1, 0, 1, 1), hard));
        assertThrows(IllegalArgumentException.class,
                () -> new ExecutionBudget(limits(1, 1, 1, 1, 0, 1), hard));
        assertThrows(IllegalArgumentException.class,
                () -> new ExecutionBudget(limits(1, 1, 1, 1, 1, 0), hard));
        assertThrows(IllegalArgumentException.class,
                () -> new ExecutionBudget(limits(
                        hard.timeoutMs() + 1,
                        hard.maxIterations(),
                        hard.maxParallelism(),
                        hard.maxDepth(),
                        hard.maxNodeExecutions(),
                        hard.maxContextBytes()), hard));
        assertThrows(IllegalArgumentException.class,
                () -> new ExecutionBudget(limits(
                        hard.timeoutMs(),
                        hard.maxIterations() + 1,
                        hard.maxParallelism(),
                        hard.maxDepth(),
                        hard.maxNodeExecutions(),
                        hard.maxContextBytes()), hard));
        assertThrows(IllegalArgumentException.class,
                () -> new ExecutionBudget(limits(
                        hard.timeoutMs(),
                        hard.maxIterations(),
                        hard.maxParallelism() + 1,
                        hard.maxDepth(),
                        hard.maxNodeExecutions(),
                        hard.maxContextBytes()), hard));
        assertThrows(IllegalArgumentException.class,
                () -> new ExecutionBudget(limits(
                        hard.timeoutMs(),
                        hard.maxIterations(),
                        hard.maxParallelism(),
                        hard.maxDepth() + 1,
                        hard.maxNodeExecutions(),
                        hard.maxContextBytes()), hard));
        assertThrows(IllegalArgumentException.class,
                () -> new ExecutionBudget(limits(
                        hard.timeoutMs(),
                        hard.maxIterations(),
                        hard.maxParallelism(),
                        hard.maxDepth(),
                        hard.maxNodeExecutions() + 1,
                        hard.maxContextBytes()), hard));
        assertThrows(IllegalArgumentException.class,
                () -> new ExecutionBudget(limits(
                        hard.timeoutMs(),
                        hard.maxIterations(),
                        hard.maxParallelism(),
                        hard.maxDepth(),
                        hard.maxNodeExecutions(),
                        hard.maxContextBytes() + 1), hard));
    }

    @Test
    void everyPublicConstructorRejectsEachCanonicalHardMaximumOverflow() {
        ExecutionLimits hard = ExecutionLimits.hardMax();
        List<ExecutionLimits> aboveHard = List.of(
                limits(hard.timeoutMs() + 1, hard.maxIterations(), hard.maxParallelism(),
                        hard.maxDepth(), hard.maxNodeExecutions(), hard.maxContextBytes()),
                limits(hard.timeoutMs(), hard.maxIterations() + 1, hard.maxParallelism(),
                        hard.maxDepth(), hard.maxNodeExecutions(), hard.maxContextBytes()),
                limits(hard.timeoutMs(), hard.maxIterations(), hard.maxParallelism() + 1,
                        hard.maxDepth(), hard.maxNodeExecutions(), hard.maxContextBytes()),
                limits(hard.timeoutMs(), hard.maxIterations(), hard.maxParallelism(),
                        hard.maxDepth() + 1, hard.maxNodeExecutions(), hard.maxContextBytes()),
                limits(hard.timeoutMs(), hard.maxIterations(), hard.maxParallelism(),
                        hard.maxDepth(), hard.maxNodeExecutions() + 1, hard.maxContextBytes()),
                limits(hard.timeoutMs(), hard.maxIterations(), hard.maxParallelism(),
                        hard.maxDepth(), hard.maxNodeExecutions(), hard.maxContextBytes() + 1)
        );

        assertEquals(1, List.of(ExecutionBudget.class.getDeclaredConstructors()).stream()
                .filter(constructor -> Modifier.isPublic(constructor.getModifiers()))
                .count());
        aboveHard.forEach(requested -> assertThrows(IllegalArgumentException.class,
                () -> new ExecutionBudget(requested)));
    }

    @Test
    void testOnlyHardMaximumCannotExceedCanonicalHardMaximum() {
        ExecutionLimits hard = ExecutionLimits.hardMax();
        ExecutionLimits raisedHard = limits(
                hard.timeoutMs() + 1,
                hard.maxIterations() + 1,
                hard.maxParallelism() + 1,
                hard.maxDepth() + 1,
                hard.maxNodeExecutions() + 1,
                hard.maxContextBytes() + 1
        );

        assertThrows(IllegalArgumentException.class,
                () -> new ExecutionBudget(raisedHard, raisedHard));
    }

    private static boolean enterDepthConcurrently(
            BudgetPath path,
            CountDownLatch start,
            CountDownLatch bothEntered,
            CountDownLatch release
    ) throws Exception {
        start.await();
        try (AutoCloseable ignored = path.enterDepth("chain")) {
            bothEntered.countDown();
            release.await();
            return true;
        }
    }

    private static ExecutionBudget budget(ExecutionLimits limits) {
        return new ExecutionBudget(limits);
    }

    private static ExecutionLimits limits(
            long timeoutMs,
            int iterations,
            int parallelism,
            int depth,
            int nodeExecutions,
            long contextBytes
    ) {
        return new ExecutionLimits(
                Duration.ofMillis(timeoutMs),
                iterations,
                parallelism,
                depth,
                nodeExecutions,
                contextBytes
        );
    }
}
