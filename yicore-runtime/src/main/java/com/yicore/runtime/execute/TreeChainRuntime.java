/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.budget.CancellationSource;
import com.yicore.runtime.budget.Deadline;
import com.yicore.runtime.budget.ExecutionBudget;
import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.compile.CompiledNode;
import com.yicore.runtime.compile.RuntimeCompiler;
import com.yicore.runtime.component.ComponentRegistry;
import com.yicore.runtime.context.DefaultExecutionContext;
import com.yicore.runtime.context.ContextMergeStrategyRegistry;
import com.yicore.runtime.error.ErrorCategory;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.error.ExecutionError;
import com.yicore.runtime.error.RuntimeFailure;
import com.yicore.runtime.ir.ChainDefinition;
import com.yicore.runtime.ir.ExecutionLimits;
import com.yicore.runtime.ir.ResiliencePolicy;
import com.yicore.runtime.script.ScriptExecutorPort;
import com.yicore.runtime.trace.TraceEventType;
import com.yicore.runtime.value.CanonicalJsonSize;
import com.yicore.runtime.value.PlainJsonValues;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static com.yicore.runtime.execute.RuntimeExecutionSupport.cancelledFailure;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.elapsedMillis;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.emit;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.event;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.executionState;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.haltedFailure;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.internalFailure;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.rethrowIfFatal;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.safeInstant;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.statusFor;

public final class TreeChainRuntime implements ChainRuntime {
    private static final String INTERNAL_MESSAGE = "Runtime execution failed";
    private static final String INVALID_LIMITS_MESSAGE = "Invalid execution limits";
    private static final String UNSUPPORTED_MESSAGE = "Unsupported runtime node type";
    /**
     * 执行结束后等待残留任务（被取消分支的收尾、trace 事件落盘）的宽限时长；
     * 超过即放弃等待，防止 runaway 任务把 execute() 拖到永不返回。
     */
    private static final Duration EXECUTOR_DRAIN_TIMEOUT = Duration.ofSeconds(5);

    private final RuntimeCompiler compiler;
    private final ComponentRegistry components;
    private final ScriptExecutorPort scripts;
    private final Supplier<String> executionIds;
    private final ContextMergeStrategyRegistry mergeStrategies;
    private final NodeExecutor nodeExecutor = this::executeNode;
    private final RuntimeNodeHandlerRegistry handlers;

    public TreeChainRuntime(RuntimeCompiler compiler, ComponentRegistry components) {
        this(compiler, components, null, () -> UUID.randomUUID().toString(),
                ContextMergeStrategyRegistry.empty());
    }

    public TreeChainRuntime(
            RuntimeCompiler compiler,
            ComponentRegistry components,
            Supplier<String> executionIds
    ) {
        this(compiler, components, null, executionIds, ContextMergeStrategyRegistry.empty());
    }

    public TreeChainRuntime(
            RuntimeCompiler compiler,
            ComponentRegistry components,
            ScriptExecutorPort scripts,
            Supplier<String> executionIds
    ) {
        this(compiler, components, scripts, executionIds, ContextMergeStrategyRegistry.empty());
    }

    public TreeChainRuntime(
            RuntimeCompiler compiler,
            ComponentRegistry components,
            ScriptExecutorPort scripts,
            Supplier<String> executionIds,
            ContextMergeStrategyRegistry mergeStrategies
    ) {
        this(compiler, components, scripts, executionIds, mergeStrategies, null);
    }

    TreeChainRuntime(
            RuntimeCompiler compiler,
            ComponentRegistry components,
            ScriptExecutorPort scripts,
            Supplier<String> executionIds,
            ContextMergeStrategyRegistry mergeStrategies,
            RuntimeNodeHandlerRegistry handlers
    ) {
        this.compiler = Objects.requireNonNull(compiler, "compiler");
        this.components = Objects.requireNonNull(components, "components");
        this.scripts = scripts;
        this.executionIds = Objects.requireNonNull(executionIds, "executionIds");
        this.mergeStrategies = Objects.requireNonNull(mergeStrategies, "mergeStrategies");
        this.handlers = handlers == null ? new RuntimeNodeHandlerRegistry(List.of(
                new ComponentNodeExecutor(),
                new ThenNodeHandler(nodeExecutor),
                new WhenNodeExecutor(nodeExecutor, this.mergeStrategies),
                new ControlFlowNodeExecutor(nodeExecutor),
                new TryNodeHandler(nodeExecutor),
                new InvocationNodeExecutor(nodeExecutor),
                new ControlSignalNodeHandler()
        )) : handlers;
    }

    @Override
    public CompiledChain compile(ChainDefinition definition) {
        return compiler.compile(definition);
    }

    @Override
    public ExecutionResult execute(CompiledChain chain, Map<String, Object> input, ExecutionOptions options) {
        Objects.requireNonNull(chain, "chain");
        Objects.requireNonNull(options, "options");
        if (options.executor() != null) {
            return executeWithExecutor(chain, input, options);
        }
        // 不用 try-with-resources：ExecutorService.close() 会无限等待所有已提交任务，
        // 组件若阻塞在不响应中断的调用上，超时返回后仍会在此挂死。
        ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        try {
            return executeWithExecutor(chain, input, new ExecutionOptions(
                    options.executionId(),
                    options.traceSink(),
                    options.cancellationSource(),
                    options.clock(),
                    executor,
                    options.limitsOverride(),
                    options.environmentCode()
            ));
        } finally {
            executor.shutdown();
            try {
                if (!executor.awaitTermination(EXECUTOR_DRAIN_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)) {
                    // 宽限期内仍未结束的任务（runaway）不再等待；虚拟线程随平台回收。
                    executor.shutdownNow();
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                executor.shutdownNow();
            }
        }
    }

    private ExecutionResult executeWithExecutor(
            CompiledChain chain,
            Map<String, Object> input,
            ExecutionOptions options
    ) {
        RuntimeStartup startup = RuntimeStartup.create(options, executionIds);
        String executionId = startup.executionId();
        Instant startedAt = startup.startedAt();
        long startedNanos = System.nanoTime();
        SequencedTraceSink traceSink = new SequencedTraceSink(options.traceSink());
        DefaultExecutionContext context = null;
        com.yicore.runtime.component.ExecutionResources resources = null;
        TerminalState terminal;

        try {
            emit(traceSink, event(
                    TraceEventType.CHAIN_STARTED,
                    executionId,
                    chain,
                    null,
                    startedAt,
                    0,
                    0,
                    Map.of(),
                    null
            ));
            if (startup.failure() != null) {
                throw startup.failure();
            }
            ExecutionLimits limits = effectiveLimits(chain, options);
            ExecutionBudget budget = new ExecutionBudget(limits);
            Deadline deadline = Deadline.at(startedAt.plusMillis(limits.timeoutMs()), options.clock());
            deadline.throwIfExpired(null);
            Map<String, Object> ownedInput;
            try {
                ownedInput = PlainJsonValues.immutableInputCopy(
                        input,
                        ExecutionLimits.hardMax().maxIterations()
                );
            } catch (PlainJsonValues.IterableLimitExceededException failure) {
                throw inputLimitFailure(ExecutionLimits.hardMax().maxIterations(), failure);
            }
            context = DefaultVariableInitializer.initialize(
                    chain.variables(),
                    ownedInput,
                    Map.of(
                            "executionId", executionId,
                            "chainCode", chain.code(),
                            "chainVersion", chain.version(),
                            "startedAt", startedAt.toString()
                    )
            );
            // Context bytes use canonical plain-JSON UTF-8 for input, vars, output, meta, and nodeResults.
            budget.checkContextSize(
                    CanonicalJsonSize.utf8Bytes(executionState(context, Map.of()), null),
                    null
            );
            NodeExecutionContext nodeContext = new NodeExecutionContext(
                    executionId,
                    chain,
                    context,
                    budget,
                    budget.rootPath(),
                    options,
                    traceSink,
                    components,
                    scripts,
                    options.cancellationToken(),
                    deadline
            );
            resources = nodeContext.resources();
            nodeExecutor.execute(chain.root(), nodeContext);
            deadline.throwIfExpired(null);
            terminal = new TerminalState(ExecutionStatus.SUCCEEDED, null);
        } catch (HaltSignal signal) {
            terminal = signal.successful()
                    ? new TerminalState(ExecutionStatus.HALTED, null)
                    : new TerminalState(ExecutionStatus.FAILED, haltedFailure(signal));
        } catch (RuntimeFailure failure) {
            terminal = new TerminalState(statusFor(failure.error()), failure.error());
        } catch (Throwable failure) {
            rethrowIfFatal(failure);
            terminal = new TerminalState(ExecutionStatus.FAILED, internalFailure(INTERNAL_MESSAGE, null));
        }

        long durationMs = elapsedMillis(startedNanos);
        var finishDetails = new java.util.LinkedHashMap<String, Object>();
        finishDetails.put("status", terminal.status().name());
        if (resources != null && !resources.revisions().isEmpty()) finishDetails.put("resourceRevisions", resources.revisions());
        emit(traceSink, event(
                TraceEventType.CHAIN_FINISHED,
                executionId,
                chain,
                null,
                safeInstant(options.clock()),
                0,
                durationMs,
                finishDetails,
                terminal.error()
        ));
        return new ExecutionResult(
                executionId,
                chain.code(),
                chain.version(),
                terminal.status(),
                context == null ? Map.of() : context.output(),
                terminal.error(),
                traceSink.events(),
                durationMs,
                traceSink.truncated()
        );
    }

    Object executeNodeForTest(CompiledNode node, NodeExecutionContext context) {
        return nodeExecutor.execute(node, context);
    }

    private Object executeNode(CompiledNode node, NodeExecutionContext context) {
        if (node == null) {
            throw new RuntimeFailure(internalFailure(UNSUPPORTED_MESSAGE, null));
        }
        String nodeId = node.sourceNodeId();
        if (!context.cleanup()) {
            context.cancellation().throwIfCancelled(nodeId);
        }
        context.deadline().throwIfExpired(nodeId);
        if (context.cleanup() && context.budget().currentThreadOwnsParallelPermit()
                && !context.budget().currentThreadHoldsParallelSlot()) {
            // 取消/超时可能使嵌套 WHEN 的父许可未恢复；finally 仍须遵守并行预算。
            // 恢复许可同样消费共享清理期限，不能为等待另开一个完整窗口。
            context.budget().resumeSuspendedParallelPermits(nodeId, new CancellationSource().token(),
                    context.deadline());
        }
        context.budget().consumeNode(nodeId);
        long startedNanos = System.nanoTime();
        boolean started = false;
        try (AutoCloseable ignored = context.budgetPath().enterDepth(nodeId)) {
            emit(context.traceSink(), event(
                    TraceEventType.NODE_STARTED,
                    context.executionId(),
                    context.chain(),
                    nodeId,
                    safeInstant(context.options().clock()),
                    1,
                    0,
                    publicBoundaryDetails(node, context, null, true),
                    null
            ));
            started = true;
            Object result = executeWithResilience(node, context);
            emit(context.traceSink(), event(
                    TraceEventType.NODE_SUCCEEDED,
                    context.executionId(),
                    context.chain(),
                    nodeId,
                    safeInstant(context.options().clock()),
                    1,
                    elapsedMillis(startedNanos),
                    publicBoundaryDetails(node, context, result, false),
                    null
            ));
            return result;
        } catch (ControlSignal signal) {
            if (started) {
                emit(context.traceSink(), event(
                        TraceEventType.NODE_SUCCEEDED,
                        context.executionId(),
                        context.chain(),
                        nodeId,
                        safeInstant(context.options().clock()),
                        1,
                        elapsedMillis(startedNanos),
                        Map.of("control", signal instanceof BreakSignal ? "BREAK" : "HALT"),
                        null
                ));
            }
            throw signal;
        } catch (RuntimeFailure failure) {
            if (started) {
                emitNodeFailure(context, nodeId, startedNanos, failure.error());
            }
            throw failure;
        } catch (Throwable failure) {
            rethrowIfFatal(failure);
            ExecutionError error = internalFailure(INTERNAL_MESSAGE, nodeId);
            if (started) {
                emitNodeFailure(context, nodeId, startedNanos, error);
            }
            throw new RuntimeFailure(error, failure);
        }
    }

    private static Map<String, Object> publicBoundaryDetails(CompiledNode node, NodeExecutionContext context, Object output, boolean started) {
        if (node.componentInvocation() == null) return started ? Map.of("nodeType", node.type().name()) : Map.of();
        var contract = node.componentInvocation();
        var details = new java.util.LinkedHashMap<String, Object>();
        details.put("nodeType", node.type().name()); details.put("componentCode", contract.code()); details.put("componentVersion", contract.version());
        try {
            Object safe = started ? contract.input().redact(InvocationMappingSupport.resolveInput(node, context)) : contract.output().redact(output);
            if (CanonicalJsonSize.utf8Bytes(safe, node.sourceNodeId()) <= 8192) details.put(started ? "publicInput" : "publicOutput", safe);
            else details.put("valuesOmitted", true);
        } catch (RuntimeException invalid) { details.put("valuesOmitted", true); }
        return details;
    }

    private Object executeWithResilience(CompiledNode node, NodeExecutionContext context) {
        ResiliencePolicy policy = node.resilience();
        if (policy == null) {
            return executeCore(node, context, 1);
        }
        for (int attempt = 1; ; attempt++) {
            if (attempt > 1) {
                context.budget().consumeNode(node.sourceNodeId());
            }
            long startedNanos = System.nanoTime();
            emit(context.traceSink(), event(
                    TraceEventType.ATTEMPT_STARTED,
                    context.executionId(),
                    context.chain(),
                    node.sourceNodeId(),
                    safeInstant(context.options().clock()),
                    attempt,
                    0,
                    Map.of(),
                    null
            ));
            try {
                Object result = executeCore(node, context, attempt);
                emitAttemptFinished(context, node.sourceNodeId(), attempt, startedNanos, "SUCCESS", null);
                return result;
            } catch (ControlSignal signal) {
                emitAttemptFinished(context, node.sourceNodeId(), attempt, startedNanos, "CONTROL", null);
                throw signal;
            } catch (RuntimeFailure failure) {
                emitAttemptFinished(
                        context, node.sourceNodeId(), attempt, startedNanos, "FAILED", failure.error());
                if (!failure.error().retryable() || attempt > policy.maxRetries()) {
                    throw failure;
                }
                waitBeforeRetry(policy.retryIntervalMs(), context, node.sourceNodeId());
            }
        }
    }

    private Object executeCore(CompiledNode node, NodeExecutionContext context, int attempt) {
        return handlers.handler(node.type()).execute(node, context, attempt);
    }

    private static void emitAttemptFinished(
            NodeExecutionContext context,
            String nodeId,
            int attempt,
            long startedNanos,
            String outcome,
            ExecutionError error
    ) {
        emit(context.traceSink(), event(
                TraceEventType.ATTEMPT_FINISHED,
                context.executionId(),
                context.chain(),
                nodeId,
                safeInstant(context.options().clock()),
                attempt,
                elapsedMillis(startedNanos),
                Map.of("outcome", outcome),
                error
        ));
    }

    private static void waitBeforeRetry(long intervalMs, NodeExecutionContext context, String nodeId) {
        if (!context.cleanup()) {
            context.cancellation().throwIfCancelled(nodeId);
        }
        context.deadline().throwIfExpired(nodeId);
        long remainingMs = intervalMs;
        while (remainingMs > 0) {
            long waitMs = Math.min(remainingMs, 25);
            try {
                Thread.sleep(waitMs);
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                if (!context.cleanup()) {
                    context.cancellation().throwIfCancelled(nodeId);
                }
                throw cancelledFailure(nodeId, "Retry wait interrupted", failure);
            }
            remainingMs -= waitMs;
            if (!context.cleanup()) {
                context.cancellation().throwIfCancelled(nodeId);
            }
            context.deadline().throwIfExpired(nodeId);
        }
    }

    /**
     * 输入物化超限（Iterable 物化达到硬上限）使用独立的 INPUT-LIMIT 错误码，
     * 与循环迭代上限（LOOP-LIMIT）区分，避免告警归因错位。
     */
    private static RuntimeFailure inputLimitFailure(int limit, RuntimeException cause) {
        return new RuntimeFailure(new ExecutionError(
                ErrorCodes.RUNTIME_INPUT_LIMIT,
                "Input materialization limit exceeded",
                null,
                null,
                ErrorCategory.LIMIT,
                false,
                Map.of("limit", limit),
                List.of()
        ), cause);
    }

    private static ExecutionLimits effectiveLimits(CompiledChain chain, ExecutionOptions options) {
        ExecutionLimits limits = options.limitsOverride() == null ? chain.limits() : options.limitsOverride();
        try {
            new ExecutionBudget(limits);
            return limits;
        } catch (IllegalArgumentException | NullPointerException failure) {
            throw new RuntimeFailure(internalFailure(INVALID_LIMITS_MESSAGE, null), failure);
        }
    }

    private static void emitNodeFailure(
            NodeExecutionContext context,
            String nodeId,
            long startedNanos,
            ExecutionError error
    ) {
        emit(context.traceSink(), event(
                TraceEventType.NODE_FAILED,
                context.executionId(),
                context.chain(),
                nodeId,
                safeInstant(context.options().clock()),
                1,
                elapsedMillis(startedNanos),
                Map.of(),
                error
        ));
    }

    private record TerminalState(ExecutionStatus status, ExecutionError error) {
    }
}
