/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.budget.BudgetPath;
import com.yicore.runtime.budget.CancellationSource;
import com.yicore.runtime.budget.CancellationToken;
import com.yicore.runtime.budget.Deadline;
import com.yicore.runtime.budget.ExecutionBudget;
import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.component.ComponentRegistry;
import com.yicore.runtime.component.ExecutionResources;
import com.yicore.runtime.context.DefaultExecutionContext;
import com.yicore.runtime.context.ExecutionContext;
import com.yicore.runtime.script.ScriptExecutorPort;
import com.yicore.runtime.trace.TraceSink;
import com.yicore.runtime.value.CanonicalJsonSize;
import com.yicore.runtime.value.PlainJsonValues;

import java.time.Clock;
import java.time.Duration;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;

public final class NodeExecutionContext {
    private static final long CLEANUP_TIMEOUT_CAP_MS = 30_000;
    private final String executionId;
    private final CompiledChain chain;
    private final ExecutionContext context;
    private final ExecutionBudget budget;
    private final BudgetPath budgetPath;
    private final ExecutionOptions options;
    private final TraceSink traceSink;
    private final ComponentRegistry components;
    private final ScriptExecutorPort scripts;
    private final CancellationToken cancellation;
    private final Deadline deadline;
    private final boolean cleanup;
    private final NodeResultsState nodeResults;
    private final ExecutionResources resources;
    private ResultExpectation resultExpectation;

    public NodeExecutionContext(
            String executionId,
            CompiledChain chain,
            ExecutionContext context,
            ExecutionBudget budget,
            BudgetPath budgetPath,
            ExecutionOptions options,
            TraceSink traceSink,
            ComponentRegistry components,
            ScriptExecutorPort scripts,
            CancellationToken cancellation,
            Deadline deadline
    ) {
        this(executionId, chain, context, budget, budgetPath, options, traceSink, components,
                scripts, cancellation, deadline, false, new NodeResultsState(), new ExecutionResources(options.environmentCode()));
    }

    NodeExecutionContext(
            String executionId,
            CompiledChain chain,
            ExecutionContext context,
            ExecutionBudget budget,
            BudgetPath budgetPath,
            ExecutionOptions options,
            TraceSink traceSink,
            ComponentRegistry components,
            ScriptExecutorPort scripts,
            CancellationToken cancellation,
            Deadline deadline,
            boolean cleanup
    ) {
        this(executionId, chain, context, budget, budgetPath, options, traceSink, components,
                scripts, cancellation, deadline, cleanup, new NodeResultsState(), new ExecutionResources(options.environmentCode()));
    }

    NodeExecutionContext(String executionId, CompiledChain chain, ExecutionContext context, ExecutionBudget budget,
            BudgetPath budgetPath, ExecutionOptions options, TraceSink traceSink, ComponentRegistry components,
            ScriptExecutorPort scripts, CancellationToken cancellation, Deadline deadline, boolean cleanup, ExecutionResources resources) {
        this(executionId, chain, context, budget, budgetPath, options, traceSink, components,
                scripts, cancellation, deadline, cleanup, new NodeResultsState(), resources);
    }

    private NodeExecutionContext(
            String executionId,
            CompiledChain chain,
            ExecutionContext context,
            ExecutionBudget budget,
            BudgetPath budgetPath,
            ExecutionOptions options,
            TraceSink traceSink,
            ComponentRegistry components,
            ScriptExecutorPort scripts,
            CancellationToken cancellation,
            Deadline deadline,
            boolean cleanup,
            NodeResultsState nodeResults,
            ExecutionResources resources
    ) {
        this.executionId = requireText(executionId, "executionId");
        this.chain = Objects.requireNonNull(chain, "chain");
        this.context = Objects.requireNonNull(context, "context");
        this.budget = Objects.requireNonNull(budget, "budget");
        this.budgetPath = Objects.requireNonNull(budgetPath, "budgetPath");
        this.options = Objects.requireNonNull(options, "options");
        this.traceSink = Objects.requireNonNull(traceSink, "traceSink");
        this.components = Objects.requireNonNull(components, "components");
        this.scripts = scripts;
        this.cancellation = Objects.requireNonNull(cancellation, "cancellation");
        this.deadline = Objects.requireNonNull(deadline, "deadline");
        this.cleanup = cleanup;
        this.nodeResults = Objects.requireNonNull(nodeResults, "nodeResults");
        this.resources = Objects.requireNonNull(resources, "resources");
    }

    public ExecutionResources resources() { return resources; }

    public String executionId() {
        return executionId;
    }

    public CompiledChain chain() {
        return chain;
    }

    public ExecutionContext context() {
        return context;
    }

    public ExecutionBudget budget() {
        return budget;
    }

    public BudgetPath budgetPath() {
        return budgetPath;
    }

    public ExecutionOptions options() {
        return options;
    }

    public TraceSink traceSink() {
        return traceSink;
    }

    public ComponentRegistry components() {
        return components;
    }

    public ScriptExecutorPort scripts() {
        return scripts;
    }

    public CancellationToken cancellation() {
        return cancellation;
    }

    public Deadline deadline() {
        return deadline;
    }

    boolean cleanup() {
        return cleanup;
    }

    NodeExecutionContext cleanupView() {
        if (cleanup) {
            return this;
        }
        // 一次外层 finally 共享同一个真实时间截止，嵌套 finally、子链和并行分支不能续期。
        // 不继承已取消令牌或已过期链期限，仍给协作式资源释放一个有限窗口。
        Deadline cleanupDeadline = Deadline.after(
                Duration.ofMillis(Math.min(budget.limits().timeoutMs(), CLEANUP_TIMEOUT_CAP_MS)),
                Clock.systemUTC());
        return new NodeExecutionContext(
                executionId, chain, context, budget, budgetPath, options, traceSink, components,
                scripts, new CancellationSource().token(), cleanupDeadline, true, nodeResults, resources
        );
    }

    /**
     * 登记"下一个完成者必须返回指定结果类型"的期望。
     *
     * <p><b>单槽约定（调用方契约，修改前必读）：</b>本对象只维护一个期望槽，
     * {@link #validateExpectedResult} 消费时会先清空槽再比对 nodeId。当前调用模式下
     * 安全的前提是——期望只由条件/选择器节点登记，而编译校验保证条件/选择器必为
     * 叶子组件（无嵌套组件），因此"登记"与"消费"之间不会有其它组件完成。
     * 若未来允许条件内嵌套组件，必须改为按 nodeId 维护期望表。
     */
    synchronized void expectResult(String nodeId, Class<? extends com.yicore.runtime.component.ComponentResult> type) {
        resultExpectation = new ResultExpectation(requireText(nodeId, "nodeId"), Objects.requireNonNull(type, "type"));
    }

    synchronized void validateExpectedResult(
            String nodeId,
            com.yicore.runtime.component.ComponentResult result,
            Runnable wrongType
    ) {
        ResultExpectation expectation = resultExpectation;
        resultExpectation = null;
        if (expectation == null || !expectation.nodeId().equals(requireText(nodeId, "nodeId"))) {
            return;
        }
        if (!expectation.type().isInstance(result)) {
            wrongType.run();
        }
    }

    synchronized void clearExpectedResult(String nodeId) {
        if (resultExpectation != null && resultExpectation.nodeId().equals(nodeId)) {
            resultExpectation = null;
        }
    }

    void commitComponent(
            String nodeId,
            DefaultExecutionContext staged,
            Object preparedNodeResult,
            boolean hasNodeResult
    ) {
        synchronized (nodeResults) {
            String key = requireText(nodeId, "nodeId");
            if (!(context instanceof DefaultExecutionContext live)) {
                throw new IllegalStateException("Execution context does not support atomic component commit");
            }
            Object safeResult = hasNodeResult ? PlainJsonValues.immutableCopy(preparedNodeResult) : null;
            live.commitWritableNamespaces(Objects.requireNonNull(staged, "staged"));
            if (safeResult != null) {
                nodeResults.values.put(key, safeResult);
                nodeResults.entryBytes.put(key, CanonicalJsonSize.entryUtf8Bytes(key, safeResult, nodeId));
            } else {
                nodeResults.values.remove(key);
                nodeResults.entryBytes.remove(key);
            }
        }
    }

    Map<String, Object> prospectiveExecutionState(
            String nodeId,
            DefaultExecutionContext staged,
            Object preparedNodeResult,
            boolean hasNodeResult
    ) {
        synchronized (nodeResults) {
            Map<String, Object> state = PlainJsonValues.mutableMapCopy(staged.snapshot().values());
            Map<String, Object> results = new java.util.TreeMap<>(nodeResults.values);
            String key = requireText(nodeId, "nodeId");
            if (hasNodeResult && preparedNodeResult != null) {
                results.put(key, PlainJsonValues.immutableCopy(preparedNodeResult));
            } else {
                results.remove(key);
            }
            state.put("nodeResults", results);
            return state;
        }
    }

    /**
     * 与 prospectiveExecutionState(...) 的完整序列化结果逐字节等价，但 nodeResults
     * 部分走增量记账（每条目只在其写入时序列化一次），消除每节点全量重序列化
     * 造成的 O(节点数 × 状态字节) 二次方开销。staged 快照部分仍按当前值计算（线性）。
     */
    long prospectiveExecutionStateBytes(
            String nodeId,
            DefaultExecutionContext staged,
            Object preparedNodeResult,
            boolean hasNodeResult
    ) {
        synchronized (nodeResults) {
            // 顶层 map = staged 快照条目 + 一个 "nodeResults" 条目
            long stagedMapBytes = CanonicalJsonSize.utf8Bytes(
                    staged.snapshot().values(), nodeId);
            long entryCount = nodeResults.entryBytes.size();
            long resultsEntriesBytes = 0;
            for (Map.Entry<String, Long> entry : nodeResults.entryBytes.entrySet()) {
                resultsEntriesBytes += entry.getValue();
            }
            String key = requireText(nodeId, "nodeId");
            Long existing = nodeResults.entryBytes.get(key);
            if (existing != null) {
                resultsEntriesBytes -= existing;
                entryCount -= 1;
            }
            if (hasNodeResult && preparedNodeResult != null) {
                entryCount += 1;
                resultsEntriesBytes += CanonicalJsonSize.entryUtf8Bytes(
                        key, PlainJsonValues.immutableCopy(preparedNodeResult), nodeId);
            }
            // 容器字节数 = 2(大括号) + Σ条目 + (条目数-1)(逗号)
            long resultsContainerBytes = entryCount == 0
                    ? 2
                    : 2 + resultsEntriesBytes + (entryCount - 1);
            // 顶层 map 在 staged 快照序列化结果上追加 nodeResults 条目：
            // 1(逗号) + len(""nodeResults"") + 1(冒号) + 容器字节
            long nodeResultsKeyBytes = 13;
            return stagedMapBytes + 1 + nodeResultsKeyBytes + 1 + resultsContainerBytes;
        }
    }

    public void putNodeResult(String nodeId, Object result) {
        synchronized (nodeResults) {
            String key = requireText(nodeId, "nodeId");
            Object safeResult = PlainJsonValues.immutableCopy(result);
            if (safeResult == null) {
                nodeResults.values.remove(key);
                nodeResults.entryBytes.remove(key);
            } else {
                nodeResults.values.put(key, safeResult);
                nodeResults.entryBytes.put(key, CanonicalJsonSize.entryUtf8Bytes(key, safeResult, nodeId));
            }
        }
    }

    public Object nodeResult(String nodeId) {
        synchronized (nodeResults) {
            return nodeResults.values.get(requireText(nodeId, "nodeId"));
        }
    }

    public Map<String, Object> nodeResults() {
        synchronized (nodeResults) {
            return Collections.unmodifiableMap(new java.util.TreeMap<>(nodeResults.values));
        }
    }

    /** 共享视图必须在同一锁下维护结果及其规范化字节账本。 */
    private static final class NodeResultsState {
        private final Map<String, Object> values = new java.util.HashMap<>();
        /** 每条目的规范化字节数（含 key 序列化与冒号）。 */
        private final Map<String, Long> entryBytes = new java.util.HashMap<>();
    }

    private record ResultExpectation(
            String nodeId,
            Class<? extends com.yicore.runtime.component.ComponentResult> type
    ) {
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }
}
