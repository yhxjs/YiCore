/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.budget.CancellationSource;
import com.yicore.runtime.budget.CancellationToken;
import com.yicore.runtime.budget.Deadline;
import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.compile.CompiledNode;
import com.yicore.runtime.context.ContextMergeStrategyRegistry;
import com.yicore.runtime.context.ContextMerger;
import com.yicore.runtime.context.ContextPatch;
import com.yicore.runtime.context.ContextSnapshot;
import com.yicore.runtime.context.DefaultExecutionContext;
import com.yicore.runtime.error.ErrorCategory;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.error.ExecutionError;
import com.yicore.runtime.error.RuntimeFailure;
import com.yicore.runtime.ir.NodeType;
import com.yicore.runtime.trace.TraceEvent;
import com.yicore.runtime.trace.TraceEventType;
import com.yicore.runtime.trace.TraceSink;
import com.yicore.runtime.value.CanonicalJsonSize;
import com.yicore.runtime.value.PlainJsonValues;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static com.yicore.runtime.execute.RuntimeExecutionSupport.elapsedMillis;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.emit;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.event;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.executionState;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.internalFailure;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.rethrowIfFatal;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.safeInstant;

/**
 * WHEN 分支节点的执行器。
 *
 * <p>语义要点（修改前必读）：
 * <ul>
 *   <li><b>并行分支</b>：每个子分支从同一 parent 快照派生独立 branch 上下文，
 *       顶层分支在共享 executor、嵌套分支在虚拟线程上运行，
 *       各自持有可独立取消的 {@link CancellationSource}；</li>
 *   <li><b>选择即取消</b>：whenMode 决定首个可选中分支——FIRST_COMPLETED 任一完成、
 *       ANY 首个成功、ALL 全部成功（FAIL_FAST 下首个失败提前选中）；
 *       选中后立即取消其余分支，被取消分支的结果只记账不合并；</li>
 *   <li><b>控制流信号</b>：若"选中"实为一条控制流结果（selected.control() != null，
 *       如取消传播/失败聚合），在收集完所有完成后抛出；</li>
 *   <li><b>合并</b>：全部完成后按 branchIndex 排序，成功分支的 patch 经
 *       {@link ContextMerger}（用户可配置 mergeStrategy）合并回 parent；</li>
 *   <li><b>嵌套 WHEN</b>：父分支等待期间暂停并行许可，返回前恢复；
 *       子分支独立竞争槽位，不占用可能已饱和的调用方 executor。</li>
 * </ul>
 */
final class WhenNodeExecutor implements RuntimeNodeHandler {
    private static final String INTERNAL_MESSAGE = "Runtime execution failed";
    private static final String UNSUPPORTED_MESSAGE = "Unsupported runtime node type";
    private static final Duration BRANCH_WAIT_SLICE = Duration.ofMillis(25);
    private static final long CANCELLATION_DRAIN_NANOS = TimeUnit.MILLISECONDS.toNanos(250);
    private static final CancellationToken CLEANUP_CANCELLATION = new CancellationSource().token();

    private final NodeExecutor nodeExecutor;
    private final ContextMergeStrategyRegistry mergeStrategies;

    WhenNodeExecutor(NodeExecutor nodeExecutor, ContextMergeStrategyRegistry mergeStrategies) {
        this.nodeExecutor = Objects.requireNonNull(nodeExecutor, "nodeExecutor");
        this.mergeStrategies = Objects.requireNonNull(mergeStrategies, "mergeStrategies");
    }

    @Override
    public Set<NodeType> types() {
        return Set.of(NodeType.WHEN);
    }

    @Override
    public Object execute(CompiledNode node, NodeExecutionContext context, int attempt) {
        boolean nested = context.budget().currentThreadOwnsParallelPermit();
        Deadline deadline = context.deadline();
        if (!nested) {
            return executeParallelWhen(node, context,
                    Objects.requireNonNull(context.options().executor(), "execution executor"), deadline);
        }
        try (AutoCloseable ignored = context.budget().suspendParallelPermits(
                node.sourceNodeId(), parallelCancellation(context), deadline)) {
            return executeParallelWhen(node, context, Thread::startVirtualThread, deadline);
        } catch (RuntimeFailure | ControlSignal failure) {
            throw failure;
        } catch (Exception failure) {
            throw new RuntimeFailure(internalFailure(INTERNAL_MESSAGE, node.sourceNodeId()), failure);
        }
    }

    private Object executeParallelWhen(
            CompiledNode node, NodeExecutionContext context, Executor executor, Deadline deadline
    ) {
        DefaultExecutionContext parent = defaultContext(context, node.sourceNodeId());
        ContextSnapshot snapshot = parent.snapshot();
        BlockingQueue<BranchResult> completions = new LinkedBlockingQueue<>();
        List<BranchControl> controls = new ArrayList<>(node.children().size());

        for (int index = 0; index < node.children().size(); index++) {
            int branchIndex = index;
            CompiledNode child = node.children().get(index);
            CancellationSource localCancellation = new CancellationSource();
            BranchControl control = new BranchControl(index, localCancellation, new AtomicReference<>());
            controls.add(control);
            DefaultExecutionContext branchContext = DefaultExecutionContext.branch(
                    snapshot,
                    child.sourceNodeId(),
                    index
            );
            NodeExecutionContext branchExecution = branchExecution(
                    context,
                    branchContext,
                    localCancellation.token()
            );
            long branchStartedNanos = System.nanoTime();
            try {
                executor.execute(() -> {
                    control.runner().set(Thread.currentThread());
                    try {
                        completions.add(executeBranch(
                                node, child, branchIndex, branchContext, branchExecution, deadline
                        ));
                    } catch (Throwable escaped) {
                        completions.add(fatalBranchResult(
                                node, child, branchIndex, branchExecution,
                                branchStartedNanos, escaped));
                    } finally {
                        control.runner().set(null);
                        Thread.interrupted();
                    }
                });
            } catch (RuntimeException failure) {
                cancelBranches(controls, -1);
                throw new RuntimeFailure(internalFailure(INTERNAL_MESSAGE, node.sourceNodeId()), failure);
            }
        }

        List<BranchResult> results = new ArrayList<>(node.children().size());
        BranchResult selected = null;
        // 整次收集共享取消计时，收到某个分支的完成信号不会重置宽限。
        long[] cancellationStartedNanos = {0};
        // 收集循环：每个分支恰好出一个结果；一旦选中即取消其余分支，
        // 取消产生的结果仍会被 takeBranchCompletion 收到（完成前不许提前返回）。
        // 等待必须有 deadline 逃逸：分支可能阻塞在不响应中断的调用上，
        // 无界 take() 会让链条超时整体失效。
        for (int remaining = node.children().size(); remaining > 0; remaining--) {
            BranchResult result = takeBranchCompletion(
                    completions, node, context, controls, deadline, cancellationStartedNanos);
            results.add(result);
            if (selected == null && result.control() != null) {
                selected = result;
                cancelBranches(controls, result.index());
                continue;
            }
            if (selected != null) {
                continue;
            }
            if ("FIRST_COMPLETED".equals(node.whenMode())) {
                selected = result;
                cancelBranches(controls, result.index());
            } else if ("ANY".equals(node.whenMode()) && result.successful()) {
                selected = result;
                cancelBranches(controls, result.index());
            } else if ("ALL".equals(node.whenMode())
                    && "FAIL_FAST".equals(node.failurePolicy())
                    && result.failure() != null) {
                selected = result;
                cancelBranches(controls, result.index());
            }
        }

        results.sort(Comparator.comparingInt(BranchResult::index));
        if (selected != null && selected.control() != null) {
            throw selected.control();
        }
        return finish(node, context, results, selected);
    }

    private Object finish(
            CompiledNode node,
            NodeExecutionContext context,
            List<BranchResult> results,
            BranchResult selected
    ) {
        return switch (node.whenMode()) {
            case "ALL" -> finishAllBranches(node, context, results, selected);
            case "ANY" -> finishAnyBranches(node, context, results, selected);
            case "FIRST_COMPLETED" -> finishFirstBranch(node, context, selected);
            default -> throw new RuntimeFailure(internalFailure(UNSUPPORTED_MESSAGE, node.sourceNodeId()));
        };
    }

    private BranchResult executeBranch(
            CompiledNode owner,
            CompiledNode child,
            int index,
            DefaultExecutionContext branchContext,
            NodeExecutionContext branchExecution,
            Deadline deadline
    ) {
        long startedNanos = System.nanoTime();
        Map<String, Object> startedDetails = branchDetails(index, child.sourceNodeId(), null);
        emit(branchExecution.traceSink(), event(
                TraceEventType.BRANCH_STARTED,
                branchExecution.executionId(),
                branchExecution.chain(),
                owner.sourceNodeId(),
                safeInstant(branchExecution.options().clock()),
                1,
                0,
                startedDetails,
                null
        ));
        BranchResult result;
        try {
            try (AutoCloseable ignored = branchExecution.budget().acquireParallelPermit(
                    owner.sourceNodeId(), parallelCancellation(branchExecution), deadline)) {
                result = executeBranchNode(child, index, branchContext, branchExecution);
            }
        } catch (ControlSignal signal) {
            result = new BranchResult(index, null, null, null, signal);
        } catch (RuntimeFailure failure) {
            result = new BranchResult(index, null, null, failure, null);
        } catch (Throwable failure) {
            rethrowIfFatal(failure);
            result = new BranchResult(
                    index,
                    null,
                    null,
                    new RuntimeFailure(internalFailure(INTERNAL_MESSAGE, child.sourceNodeId()), failure),
                    null
            );
        }
        String outcome = branchOutcome(result);
        emit(branchExecution.traceSink(), event(
                TraceEventType.BRANCH_FINISHED,
                branchExecution.executionId(),
                branchExecution.chain(),
                owner.sourceNodeId(),
                safeInstant(branchExecution.options().clock()),
                1,
                elapsedMillis(startedNanos),
                branchDetails(index, child.sourceNodeId(), outcome),
                result.failure() == null ? null : result.failure().error()
        ));
        return result;
    }

    /**
     * executeBranch 经 rethrowIfFatal 会把致命 Error（StackOverflowError 等）
     * 重抛逃逸；此时分支 runnable 必须补交一个失败 BranchResult 并补发
     * BRANCH_FINISHED，否则收集循环收不到该分支的完成信号，只能挂到
     * deadline。逃逸的 Error 不再重抛；本模块无 slf4j 依赖，错误类型经
     * TraceSink 按既有失败路径记录。
     */
    private static BranchResult fatalBranchResult(
            CompiledNode owner,
            CompiledNode child,
            int index,
            NodeExecutionContext branchExecution,
            long startedNanos,
            Throwable escaped
    ) {
        RuntimeFailure failure = new RuntimeFailure(
                internalFailure(INTERNAL_MESSAGE, child.sourceNodeId()), escaped);
        BranchResult result = new BranchResult(index, null, null, failure, null);
        emit(branchExecution.traceSink(), event(
                TraceEventType.BRANCH_FINISHED,
                branchExecution.executionId(),
                branchExecution.chain(),
                owner.sourceNodeId(),
                safeInstant(branchExecution.options().clock()),
                1,
                elapsedMillis(startedNanos),
                branchDetails(index, child.sourceNodeId(), branchOutcome(result)),
                failure.error()
        ));
        return result;
    }

    private BranchResult executeBranchNode(
            CompiledNode child,
            int index,
            DefaultExecutionContext branchContext,
            NodeExecutionContext branchExecution
    ) {
        if (!branchExecution.cleanup()) {
            branchExecution.cancellation().throwIfCancelled(child.sourceNodeId());
        }
        Object value = nodeExecutor.execute(child, branchExecution);
        return new BranchResult(index, value, branchContext.patch(), null, null);
    }

    private static NodeExecutionContext branchExecution(
            NodeExecutionContext parent,
            DefaultExecutionContext branchContext,
            CancellationToken localCancellation
    ) {
        return new NodeExecutionContext(
                parent.executionId(),
                parent.chain(),
                branchContext,
                parent.budget(),
                parent.budgetPath().fork(),
                parent.options(),
                parent.traceSink(),
                parent.components(),
                parent.scripts(),
                new BranchCancellationToken(parent.cancellation(), localCancellation),
                parent.deadline(),
                parent.cleanup(),
                parent.resources()
        );
    }

    private Object finishAllBranches(
            CompiledNode node,
            NodeExecutionContext context,
            List<BranchResult> results,
            BranchResult selected
    ) {
        if (selected != null && selected.failure() != null && "FAIL_FAST".equals(node.failurePolicy())) {
            throw selected.failure();
        }
        List<BranchResult> failures = failedBranches(results);
        if (!failures.isEmpty()) {
            throw aggregateFailures(failures);
        }
        mergeBranchPatches(node, context, results);
        return results.isEmpty() ? null : results.getLast().value();
    }

    private Object finishAnyBranches(
            CompiledNode node,
            NodeExecutionContext context,
            List<BranchResult> results,
            BranchResult selected
    ) {
        if (selected != null && selected.successful()) {
            mergeBranchPatches(node, context, List.of(selected));
            return selected.value();
        }
        List<BranchResult> failures = failedBranches(results);
        if (failures.isEmpty()) {
            throw new RuntimeFailure(internalFailure(INTERNAL_MESSAGE, node.sourceNodeId()));
        }
        throw aggregateFailures(failures);
    }

    private Object finishFirstBranch(
            CompiledNode node,
            NodeExecutionContext context,
            BranchResult selected
    ) {
        if (selected == null) {
            throw new RuntimeFailure(internalFailure(INTERNAL_MESSAGE, node.sourceNodeId()));
        }
        if (selected.failure() != null) {
            throw selected.failure();
        }
        mergeBranchPatches(node, context, List.of(selected));
        return selected.value();
    }

    private void mergeBranchPatches(
            CompiledNode node,
            NodeExecutionContext context,
            List<BranchResult> results
    ) {
        DefaultExecutionContext parent = defaultContext(context, node.sourceNodeId());
        DefaultExecutionContext staged = DefaultExecutionContext.branch(
                parent.snapshot(),
                node.sourceNodeId() + "-merge",
                0
        );
        List<ContextPatch> patches = results.stream()
                .filter(BranchResult::successful)
                .map(BranchResult::patch)
                .toList();
        ContextMerger.merge(staged, patches, context.chain().variables(), mergeStrategies);
        context.budget().checkContextSize(
                CanonicalJsonSize.utf8Bytes(executionState(staged, context.nodeResults()), node.sourceNodeId()),
                node.sourceNodeId()
        );
        parent.commitWritableNamespaces(staged);
        emit(context.traceSink(), event(
                TraceEventType.CONTEXT_PATCH_APPLIED,
                context.executionId(),
                context.chain(),
                node.sourceNodeId(),
                safeInstant(context.options().clock()),
                1,
                0,
                Map.of("branchCount", patches.size()),
                null
        ));
    }

    private static DefaultExecutionContext defaultContext(NodeExecutionContext context, String nodeId) {
        if (context.context() instanceof DefaultExecutionContext defaultContext) {
            return defaultContext;
        }
        throw new RuntimeFailure(internalFailure(INTERNAL_MESSAGE, nodeId));
    }

    private static List<BranchResult> failedBranches(List<BranchResult> results) {
        return results.stream()
                .filter(result -> result.failure() != null)
                .toList();
    }

    private static RuntimeFailure aggregateFailures(List<BranchResult> failures) {
        ExecutionError primary = failures.getFirst().failure().error();
        List<ExecutionError> suppressed = new ArrayList<>(primary.suppressedErrors());
        for (int index = 1; index < failures.size(); index++) {
            suppressed.add(failures.get(index).failure().error());
        }
        ExecutionError aggregate = new ExecutionError(
                primary.code(),
                primary.message(),
                primary.nodeId(),
                primary.componentCode(),
                primary.category(),
                primary.retryable(),
                primary.details(),
                suppressed
        );
        return new RuntimeFailure(aggregate, failures.getFirst().failure());
    }

    private static BranchResult takeBranchCompletion(
            BlockingQueue<BranchResult> completions,
            CompiledNode node,
            NodeExecutionContext context,
            List<BranchControl> controls,
            Deadline deadline,
            long[] cancellationStartedNanos
    ) {
        String nodeId = node.sourceNodeId();
        while (true) {
            try {
                CancellationToken cancellation = parallelCancellation(context);
                if (cancellation.isCancelled()) {
                    if (cancellationStartedNanos[0] == 0) {
                        cancellationStartedNanos[0] = System.nanoTime();
                    }
                    // 保留已结束分支的具体错误与 IR 顺序；不响应取消的分支最多宽限 250ms。
                    if (System.nanoTime() - cancellationStartedNanos[0] >= CANCELLATION_DRAIN_NANOS) {
                        cancellation.throwIfCancelled(nodeId);
                    }
                }
                deadline.throwIfExpired(nodeId);
            } catch (RuntimeFailure failure) {
                // 分支可能仍阻塞在不响应中断的调用上；先取消再抛超时，
                // 避免收集线程在超时后继续无界等待。
                cancelBranches(controls, -1);
                throw failure;
            }
            try {
                BranchResult result = completions.poll(branchWaitSlice(deadline).toMillis(), TimeUnit.MILLISECONDS);
                if (result != null) {
                    return result;
                }
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                cancelBranches(controls, -1);
                throw new RuntimeFailure(new ExecutionError(
                        ErrorCodes.RUNTIME_CANCELLED,
                        "Interrupted while waiting for parallel branches",
                        nodeId,
                        null,
                        ErrorCategory.CANCELLED,
                        false,
                        Map.of(),
                        List.of()
                ), failure);
            }
        }
    }

    private static CancellationToken parallelCancellation(NodeExecutionContext context) {
        return context.cleanup() ? CLEANUP_CANCELLATION : context.cancellation();
    }

    /**
     * 分支完成等待的分片时长：取 25ms 分片与 deadline 剩余时间的较小值，
     * 保证每轮等待后都有机会检查 deadline 与取消令牌。
     */
    private static Duration branchWaitSlice(Deadline deadline) {
        Duration remaining = deadline.remaining();
        return remaining.compareTo(BRANCH_WAIT_SLICE) < 0 ? remaining : BRANCH_WAIT_SLICE;
    }

    private static void cancelBranches(List<BranchControl> controls, int retainedIndex) {
        for (BranchControl control : controls) {
            if (control.index() == retainedIndex) {
                continue;
            }
            control.cancellation().cancel("Parallel branch cancelled");
            Thread runner = control.runner().get();
            if (runner != null) {
                runner.interrupt();
            }
        }
    }

    private static Map<String, Object> branchDetails(int index, String childId, String outcome) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("branchIndex", index);
        details.put("branchNodeId", childId);
        if (outcome != null) {
            details.put("outcome", outcome);
        }
        return details;
    }

    private static String branchOutcome(BranchResult result) {
        if (result.control() != null) {
            return result.control() instanceof BreakSignal ? "BREAK" : "HALT";
        }
        if (result.failure() == null) {
            return "SUCCESS";
        }
        return result.failure().error().category() == ErrorCategory.CANCELLED ? "CANCELLED" : "FAIL";
    }

    private record BranchControl(
            int index,
            CancellationSource cancellation,
            AtomicReference<Thread> runner
    ) {
    }

    private record BranchResult(
            int index,
            Object value,
            ContextPatch patch,
            RuntimeFailure failure,
            ControlSignal control
    ) {
        private boolean successful() {
            return failure == null && control == null;
        }
    }
}
