/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.budget;

import com.yicore.runtime.error.ErrorCategory;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.error.ExecutionError;
import com.yicore.runtime.error.RuntimeFailure;
import com.yicore.runtime.ir.ExecutionLimits;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 执行预算：链条级资源上限（节点数、迭代数、并行槽位、上下文字节）的单一强制点。
 *
 * <p>预算实例每次执行新建，所有入口（调试/业务 API/Webhook/回调/调度）共享同一约束；
 * {@code ExecutionLimits.hardMax()} 在此兜底，limits override 无法突破硬上限。
 * 并行槽位由公平信号量承载；ThreadLocal 跟踪当前线程的许可句柄，嵌套 WHEN
 * 等待子分支时暂停许可，返回前恢复，避免槽位自死锁而不改变分支竞争语义。
 */
public final class ExecutionBudget {
    private final ExecutionLimits limits;
    private final ExecutionBudget parent;
    private final AtomicInteger nodeExecutions = new AtomicInteger();
    private final AtomicInteger iterations = new AtomicInteger();
    private final Semaphore parallelSlots;
    private final ThreadLocal<List<ParallelPermit>> heldParallelSlots =
            ThreadLocal.withInitial(ArrayList::new);

    public ExecutionBudget(ExecutionLimits limits) {
        this(limits, ExecutionLimits.hardMax());
    }

    ExecutionBudget(ExecutionLimits limits, ExecutionLimits hardMax) {
        this(limits, hardMax, null);
    }

    private ExecutionBudget(ExecutionLimits limits, ExecutionLimits hardMax, ExecutionBudget parent) {
        this.parent = parent;
        this.limits = Objects.requireNonNull(limits, "limits");
        ExecutionLimits canonicalHardMax = ExecutionLimits.hardMax();
        ExecutionLimits validatedHardMax = Objects.requireNonNull(hardMax, "hardMax");
        validate(validatedHardMax, canonicalHardMax);
        validate(limits, validatedHardMax);
        validate(limits, canonicalHardMax);
        this.parallelSlots = new Semaphore(limits.maxParallelism(), true);
    }

    /** Each component tightens local limits while every consumption also counts against its ancestors. */
    public ExecutionBudget componentScope(ExecutionLimits requested) {
        validate(requested, ExecutionLimits.hardMax());
        var effective = new ExecutionLimits(Math.min(limits.timeoutMs(), requested.timeoutMs()),
                Math.min(limits.maxIterations(), requested.maxIterations()), Math.min(limits.maxParallelism(), requested.maxParallelism()),
                Math.min(limits.maxDepth(), requested.maxDepth()), Math.min(limits.maxNodeExecutions(), requested.maxNodeExecutions()),
                Math.min(limits.maxContextBytes(), requested.maxContextBytes()));
        return new ExecutionBudget(effective, ExecutionLimits.hardMax(), this);
    }

    public ExecutionLimits limits() {
        return limits;
    }

    public int nodeExecutions() {
        return nodeExecutions.get();
    }

    public int iterations() {
        return iterations.get();
    }

    public BudgetPath rootPath() {
        return new BudgetPath(limits.maxDepth(), 0);
    }

    public int availableParallelPermits() {
        return parallelSlots.availablePermits();
    }

    public boolean currentThreadHoldsParallelSlot() {
        return heldParallelSlots.get().stream().anyMatch(permit -> permit.state.get() == PermitState.HELD)
                || parent != null && parent.currentThreadHoldsParallelSlot();
    }

    public boolean currentThreadOwnsParallelPermit() {
        return !heldParallelSlots.get().isEmpty() || parent != null && parent.currentThreadOwnsParallelPermit();
    }

    public void consumeNode(String nodeId) {
        if (parent != null) parent.consumeNode(nodeId);
        incrementWithin(nodeExecutions, limits.maxNodeExecutions(), () -> limitFailure(
                ErrorCodes.RUNTIME_NODE_LIMIT,
                "Node execution limit exceeded",
                nodeId,
                Map.of("limit", limits.maxNodeExecutions())
        ));
    }

    public void consumeIteration(String nodeId) {
        if (parent != null) parent.consumeIteration(nodeId);
        incrementWithin(iterations, limits.maxIterations(), () -> limitFailure(
                ErrorCodes.RUNTIME_LOOP_LIMIT,
                "Iteration limit exceeded",
                nodeId,
                Map.of("limit", limits.maxIterations())
        ));
    }

    public AutoCloseable acquireParallelPermit(String nodeId) {
        return acquireParallelPermit(nodeId, null, null);
    }

    public AutoCloseable acquireParallelPermit(
            String nodeId, CancellationToken cancellation, Deadline deadline
    ) {
        AutoCloseable inherited = parent == null ? null : parent.acquireParallelPermit(nodeId, cancellation, deadline);
        try {
            awaitParallelSlot(nodeId, cancellation, deadline);
            ParallelPermit permit = new ParallelPermit();
            heldParallelSlots.get().add(permit);
            return new IdempotentHandle(() -> { try { permit.close(); } finally { close(inherited); } });
        } catch (RuntimeException failure) { close(inherited); throw failure; }
    }

    public AutoCloseable suspendParallelPermits(
            String nodeId, CancellationToken cancellation, Deadline deadline
    ) {
        AutoCloseable inherited = parent == null ? null : parent.suspendParallelPermits(nodeId, cancellation, deadline);
        List<ParallelPermit> suspended = List.copyOf(heldParallelSlots.get());
        for (ParallelPermit permit : suspended) {
            if (permit.state.compareAndSet(PermitState.HELD, PermitState.SUSPENDED)) {
                parallelSlots.release();
            }
        }
        return new IdempotentHandle(() -> {
            close(inherited);
            resumeParallelPermits(suspended, nodeId, cancellation, deadline);
        });
    }

    public void resumeSuspendedParallelPermits(
            String nodeId, CancellationToken cancellation, Deadline deadline
    ) {
        if (parent != null) parent.resumeSuspendedParallelPermits(nodeId, cancellation, deadline);
        resumeParallelPermits(List.copyOf(heldParallelSlots.get()), nodeId, cancellation, deadline);
    }

    private void resumeParallelPermits(
            List<ParallelPermit> permits, String nodeId, CancellationToken cancellation, Deadline deadline
    ) {
        for (ParallelPermit permit : permits) {
            if (permit.state.get() == PermitState.SUSPENDED) {
                awaitParallelSlot(nodeId, cancellation, deadline);
                if (!permit.state.compareAndSet(PermitState.SUSPENDED, PermitState.HELD)) {
                    parallelSlots.release();
                }
            }
        }
    }

    private void awaitParallelSlot(String nodeId, CancellationToken cancellation, Deadline deadline) {
        try {
            while (true) {
                checkParallelWait(nodeId, cancellation, deadline);
                if (parallelSlots.tryAcquire(25, TimeUnit.MILLISECONDS)) {
                    try {
                        checkParallelWait(nodeId, cancellation, deadline);
                        return;
                    } catch (RuntimeException failure) {
                        parallelSlots.release();
                        throw failure;
                    }
                }
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new RuntimeFailure(new ExecutionError(
                    ErrorCodes.RUNTIME_CANCELLED,
                    "Interrupted while waiting for a parallel execution slot",
                    nodeId,
                    null,
                    ErrorCategory.CANCELLED,
                    false,
                    Map.of(),
                    List.of()
            ), exception);
        }
    }

    private static void checkParallelWait(String nodeId, CancellationToken cancellation, Deadline deadline) {
        if (cancellation != null) {
            cancellation.throwIfCancelled(nodeId);
        }
        if (deadline != null) {
            deadline.throwIfExpired(nodeId);
        }
    }

    public void checkContextSize(long bytes, String nodeId) {
        if (parent != null) parent.checkContextSize(bytes, nodeId);
        if (bytes < 0) {
            throw new IllegalArgumentException("bytes must not be negative");
        }
        if (bytes > limits.maxContextBytes()) {
            throw limitFailure(
                    ErrorCodes.RUNTIME_CONTEXT_LIMIT,
                    "Context size limit exceeded",
                    nodeId,
                    Map.of("actualBytes", bytes, "limitBytes", limits.maxContextBytes())
            );
        }
    }

    public void checkContextSize(long bytes) {
        checkContextSize(bytes, null);
    }

    private static void incrementWithin(AtomicInteger counter, int limit, FailureSupplier failureSupplier) {
        while (true) {
            int current = counter.get();
            if (current >= limit) {
                throw failureSupplier.get();
            }
            if (counter.compareAndSet(current, current + 1)) {
                return;
            }
        }
    }

    private static void close(AutoCloseable handle) {
        if (handle == null) return;
        try { handle.close(); }
        catch (RuntimeException failure) { throw failure; }
        catch (Exception failure) { throw new IllegalStateException("Unable to release execution permit", failure); }
    }

    private static RuntimeFailure limitFailure(
            String code,
            String message,
            String nodeId,
            Map<String, Object> details
    ) {
        return new RuntimeFailure(new ExecutionError(
                code,
                message,
                nodeId,
                null,
                ErrorCategory.LIMIT,
                false,
                details,
                List.of()
        ));
    }

    private static void validate(ExecutionLimits requested, ExecutionLimits hardMax) {
        positive(requested.timeoutMs(), "timeoutMs");
        positive(requested.maxIterations(), "maxIterations");
        positive(requested.maxParallelism(), "maxParallelism");
        positive(requested.maxDepth(), "maxDepth");
        positive(requested.maxNodeExecutions(), "maxNodeExecutions");
        positive(requested.maxContextBytes(), "maxContextBytes");
        notAbove(requested.timeoutMs(), hardMax.timeoutMs(), "timeoutMs");
        notAbove(requested.maxIterations(), hardMax.maxIterations(), "maxIterations");
        notAbove(requested.maxParallelism(), hardMax.maxParallelism(), "maxParallelism");
        notAbove(requested.maxDepth(), hardMax.maxDepth(), "maxDepth");
        notAbove(requested.maxNodeExecutions(), hardMax.maxNodeExecutions(), "maxNodeExecutions");
        notAbove(requested.maxContextBytes(), hardMax.maxContextBytes(), "maxContextBytes");
    }

    private static void positive(long value, String name) {
        if (value <= 0) {
            throw new IllegalArgumentException(name + " must be greater than zero");
        }
    }

    private static void notAbove(long value, long maximum, String name) {
        if (value > maximum) {
            throw new IllegalArgumentException(name + " exceeds hard maximum " + maximum);
        }
    }

    @FunctionalInterface
    private interface FailureSupplier {
        RuntimeFailure get();
    }

    private enum PermitState { HELD, SUSPENDED, CLOSED }

    private final class ParallelPermit implements AutoCloseable {
        private final AtomicReference<PermitState> state = new AtomicReference<>(PermitState.HELD);

        @Override
        public void close() {
            PermitState previous = state.getAndSet(PermitState.CLOSED);
            if (previous == PermitState.CLOSED) {
                return;
            }
            List<ParallelPermit> permits = heldParallelSlots.get();
            permits.remove(this);
            if (permits.isEmpty()) {
                heldParallelSlots.remove();
            }
            if (previous == PermitState.HELD) {
                parallelSlots.release();
            }
        }
    }

    private static final class IdempotentHandle implements AutoCloseable {
        private final AtomicBoolean closed = new AtomicBoolean();
        private final Runnable release;

        private IdempotentHandle(Runnable release) {
            this.release = release;
        }

        @Override
        public void close() {
            if (closed.compareAndSet(false, true)) {
                release.run();
            }
        }
    }
}
