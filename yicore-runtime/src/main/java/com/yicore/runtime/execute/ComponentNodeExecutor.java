/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.budget.CancellationSource;
import com.yicore.runtime.budget.CancellationToken;
import com.yicore.runtime.compile.CompiledNode;
import com.yicore.runtime.component.BooleanResult;
import com.yicore.runtime.component.ComponentKind;
import com.yicore.runtime.component.ComponentRequest;
import com.yicore.runtime.component.ComponentResult;
import com.yicore.runtime.component.RuntimeComponent;
import com.yicore.runtime.component.SwitchResult;
import com.yicore.runtime.component.ValueResult;
import com.yicore.runtime.component.VoidResult;
import com.yicore.runtime.context.DefaultExecutionContext;
import com.yicore.runtime.context.ExecutionContext;
import com.yicore.runtime.context.MutableContext;
import com.yicore.runtime.error.ErrorCategory;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.error.ExecutionError;
import com.yicore.runtime.error.RuntimeFailure;
import com.yicore.runtime.ir.NodeType;
import com.yicore.runtime.ir.ResiliencePolicy;
import com.yicore.runtime.value.CanonicalJsonSize;
import com.yicore.runtime.value.PlainJsonValues;
import com.yicore.runtime.trace.NodeDataCapture;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static com.yicore.runtime.execute.RuntimeExecutionSupport.INTERNAL_MESSAGE;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.MISSING_RESULT_VALUE;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.conditionFailure;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.internalFailure;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.interruptedAttemptFailure;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.rejectOverlappingTargets;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.resultValue;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.rethrowIfFatal;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.verifiedRuntimeControlFailure;

final class ComponentNodeExecutor implements RuntimeNodeHandler {
    // runtime 模块无日志门面依赖：System.Logger（JDK 自带，JUL 后端）保持零新增依赖。
    private static final System.Logger ESCAPE_LOG =
            System.getLogger(ComponentNodeExecutor.class.getName());
    private static final String COMPONENT_MESSAGE = "Component execution failed";
    private static final String TIMEOUT_MESSAGE = "Node execution timed out";
    private static final long WAIT_SLICE_MS = 25;
    private static final long CANCEL_GRACE_MS = 250;
    // 366 天的毫秒数；TimeUnit.MILLISECONDS.toNanos(该值) 仍在 long 范围内。
    private static final long TIMEOUT_CEILING_MS = 366L * 24 * 60 * 60 * 1000;

    @Override
    public Set<NodeType> types() {
        return Set.of(NodeType.COMPONENT);
    }

    @Override
    public Object execute(CompiledNode node, NodeExecutionContext context, int attempt) {
        var capture = new NodeDataCapture();
        boolean committed = false;
        try {
            Object result = executeCaptured(node, context, attempt, capture);
            committed = true;
            return result;
        } finally {
            capture.finish(committed, (type, details) -> RuntimeExecutionSupport.emit(context.traceSink(),
                    RuntimeExecutionSupport.event(type, context.executionId(), context.chain(), node.sourceNodeId(),
                            RuntimeExecutionSupport.safeInstant(context.options().clock()), attempt, 0, details, null)));
        }
    }

    private Object executeCaptured(CompiledNode node, NodeExecutionContext context, int attempt, NodeDataCapture capture) {
        RuntimeComponent component = node.component();
        if (component == null) {
            throw new RuntimeFailure(new ExecutionError(
                    ErrorCodes.COMPONENT_NOT_FOUND,
                    "Compiled component is unavailable",
                    node.sourceNodeId(),
                    node.componentCode(),
                    ErrorCategory.COMPONENT,
                    false,
                    Map.of(),
                    List.of()
            ));
        }
        if (!(context.context() instanceof DefaultExecutionContext liveContext)) {
            throw new RuntimeFailure(internalFailure(INTERNAL_MESSAGE, node.sourceNodeId()));
        }
        DefaultExecutionContext staged = DefaultExecutionContext.branch(
                liveContext.snapshot(), node.sourceNodeId(), 0);
        CancellationSource attemptCancellation = new CancellationSource();
        CancellationToken attemptToken = new BranchCancellationToken(
                context.cancellation(), attemptCancellation.token());
        ComponentRequest request = new ComponentRequest(
                node.sourceNodeId(),
                new ReadOnlyExecutionContext(staged),
                new MutableExecutionContext(staged),
                boundConfig(node, staged),
                attemptToken,
                context.deadline(),
                context.executionId(),
                attempt,
                context.resources(),
                capture
        );
        ComponentResult result;
        try {
            result = invokeTimedAttempt(
                    () -> component.execute(request),
                    effectiveComponentTimeoutMs(node, context),
                    node,
                    context,
                    attemptCancellation);
            attemptCancellation.token().throwIfCancelled(node.sourceNodeId());
        } catch (AttemptTimeout failure) {
            throw timeoutFailure(node, failure);
        } catch (RuntimeExecutionSupport.AttemptInterrupted failure) {
            throw interruptedAttemptFailure(context, node, failure.getCause());
        } catch (RuntimeExecutionSupport.AttemptInfrastructureFailure failure) {
            throw new RuntimeFailure(internalFailure(INTERNAL_MESSAGE, node.sourceNodeId()), failure.getCause());
        } catch (ControlSignal signal) {
            throw signal;
        } catch (Throwable failure) {
            rethrowIfFatal(failure);
            if (failure instanceof RuntimeFailure runtimeFailure) {
                RuntimeFailure verifiedControl = verifiedRuntimeControlFailure(runtimeFailure, context, node);
                if (verifiedControl != null) {
                    throw verifiedControl;
                }
                RuntimeFailure verifiedRetryable = verifiedRetryableComponentFailure(runtimeFailure, node);
                if (verifiedRetryable != null) {
                    throw verifiedRetryable;
                }
                if (ErrorCodes.COMPONENT_ACTION_FAILED.equals(runtimeFailure.code())
                        && runtimeFailure.error().category() == ErrorCategory.COMPONENT
                        && !runtimeFailure.error().retryable()) {
                    // 有意的规范化（canonicalization）：组件是（可能第三方的）动作插件、不可信，
                    // 其自报的 details/suppressedErrors/nodeId/componentCode 一律丢弃重建为
                    // 规范字段，防止伪造或经错误面泄露（见 ComponentExecutionTest 相应断言）。
                    // 诊断信息经 trace 层的 attempt 事件与 RedactingTraceSink 获取。
                    throw new RuntimeFailure(new ExecutionError(
                            ErrorCodes.COMPONENT_ACTION_FAILED,
                            "Action execution failed",
                            node.sourceNodeId(),
                            node.componentCode(),
                            ErrorCategory.COMPONENT,
                            false,
                            Map.of(),
                            List.of()
                    ), runtimeFailure);
                }
            }
            throw componentFailure(node, failure);
        }
        if (result == null) {
            context.clearExpectedResult(node.sourceNodeId());
            throw componentFailure(node, null);
        }
        context.validateExpectedResult(node.sourceNodeId(), result, () -> {
            if (node.componentKind() == ComponentKind.CONDITION) {
                throw conditionFailure(node.sourceNodeId());
            }
            throw componentFailure(node, null);
        });
        Object localValue = localValue(result);
        boolean hasNodeResult = !(result instanceof VoidResult);
        if (hasNodeResult) {
            applyResultMappings(node, localValue, staged);
        }
        context.budget().checkContextSize(
                context.prospectiveExecutionStateBytes(
                        node.sourceNodeId(), staged, localValue, hasNodeResult),
                node.sourceNodeId()
        );
        context.commitComponent(node.sourceNodeId(), staged, localValue, hasNodeResult);
        return result;
    }

    /**
     * COMPONENT 节点的有效超时。
     *
     * <p>组件是（可能第三方的）动作插件、不可信，超时不能是"自愿加入"：未配置
     * resilience.timeoutMs 时以 chain deadline 的剩余时间兜底，强制走分片等待的
     * invokeTimedAttempt（每个 25ms 切片检查取消与 deadline），与 SCRIPT 节点的
     * effectiveScriptTimeout 语义对齐。cleanup（TRY.finally）模式消费该清理阶段
     * 共享 deadline 的剩余时间，不为每次组件调用重新创建清理预算。
     */
    private static long effectiveComponentTimeoutMs(CompiledNode node, NodeExecutionContext context) {
        ResiliencePolicy policy = node.resilience();
        if (policy != null && policy.timeoutMs() > 0) {
            return policy.timeoutMs();
        }
        long remainingMs = Math.max(1, context.deadline().remaining().toMillis());
        // TimeUnit.toNanos 在超大毫秒值上会溢出抛异常；封顶到 366 天（ns 安全），
        // 对 unlimited deadline 而言等效于"无超时但保持取消/deadline 切片检查"。
        return Math.min(remainingMs, TIMEOUT_CEILING_MS);
    }

    private static <T> T invokeTimedAttempt(
            Callable<T> invocation,
            long timeoutMs,
            CompiledNode node,
            NodeExecutionContext context,
            CancellationSource attemptCancellation
    ) throws Throwable {
        CountDownLatch finished = new CountDownLatch(1);
        FutureTask<T> future = new FutureTask<>(() -> {
            try {
                return invocation.call();
            } finally {
                finished.countDown();
            }
        });
        try {
            // 并行分支线程（包括许可暂停后的 finally）不能用 options.executor()：
            // 槽位线程会阻塞等待自己提交的任务，
            // 有界 executor 会饥饿死锁，因此用虚拟线程；executor 为 null（最小装配）
            // 时同样落到虚拟线程，保证兜底超时路径始终可用。
            if (context.budget().currentThreadOwnsParallelPermit()
                    || context.options().executor() == null) {
                Thread.startVirtualThread(future);
            } else {
                context.options().executor().execute(future);
            }
        } catch (RuntimeException failure) {
            throw new RuntimeExecutionSupport.AttemptInfrastructureFailure(failure);
        }

        long timeoutNanos = TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        long startedNanos = System.nanoTime();
        try {
            while (true) {
                if (!context.cleanup()) {
                    context.cancellation().throwIfCancelled(node.sourceNodeId());
                }
                context.deadline().throwIfExpired(node.sourceNodeId());
                long remainingNanos = timeoutNanos - (System.nanoTime() - startedNanos);
                if (remainingNanos <= 0) {
                    throw new AttemptTimeout();
                }
                long waitNanos = Math.min(
                        remainingNanos,
                        TimeUnit.MILLISECONDS.toNanos(WAIT_SLICE_MS)
                );
                try {
                    T result = future.get(waitNanos, TimeUnit.NANOSECONDS);
                    if (context.cleanup()) {
                        context.deadline().throwIfExpired(node.sourceNodeId());
                    }
                    if (System.nanoTime() - startedNanos >= timeoutNanos) {
                        throw new AttemptTimeout();
                    }
                    return result;
                } catch (TimeoutException ignored) {
                    // Recheck timeout, cancellation, and the chain deadline on the next bounded slice.
                } catch (ExecutionException failure) {
                    throw failure.getCause();
                }
            }
        } catch (AttemptTimeout failure) {
            attemptCancellation.cancel(TIMEOUT_MESSAGE);
            future.cancel(true);
            awaitAttemptFinish(finished);
            observeAttemptEscape(finished, node);
            throw failure;
        } catch (RuntimeFailure failure) {
            attemptCancellation.cancel(failure.error().message());
            future.cancel(true);
            awaitAttemptFinish(finished);
            observeAttemptEscape(finished, node);
            throw failure;
        } catch (InterruptedException failure) {
            attemptCancellation.cancel("Node attempt interrupted");
            future.cancel(true);
            Thread.interrupted();
            awaitAttemptFinish(finished);
            observeAttemptEscape(finished, node);
            Thread.currentThread().interrupt();
            throw new RuntimeExecutionSupport.AttemptInterrupted(failure);
        }
    }

    // 逃逸观测：cancel(true) + 250ms 优雅期后即抛出，不等待真正终止。若优雅期内
    // 线程未结束（如组件吞掉中断仍在运行），attempt 可能继续占用资源并改动上下文，
    // 这里输出含组件名的结构化告警，供生产侧监控超时治理失效的组件。
    private static void observeAttemptEscape(CountDownLatch finished, CompiledNode node) {
        if (finished.getCount() > 0) {
            ESCAPE_LOG.log(
                    System.Logger.Level.WARNING,
                    "Component attempt escaped its cancel grace period and may still be "
                            + "running: nodeId={0} componentCode={1}",
                    new Object[] {node.sourceNodeId(), node.componentCode()});
        }
    }

    private static void awaitAttemptFinish(CountDownLatch finished) {
        try {
            finished.await(CANCEL_GRACE_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
        }
    }

    private static Object localValue(ComponentResult result) {
        return switch (result) {
            case ValueResult value -> value.value();
            case BooleanResult value -> value.value();
            case SwitchResult value -> value.value();
            case VoidResult ignored -> null;
        };
    }

    /** Explicit JSON input mappings bind component configuration; text is never evaluated. */
    private static Map<String, Object> boundConfig(CompiledNode node, DefaultExecutionContext context) {
        Map<String, Object> config = PlainJsonValues.mutableMapCopy(node.config());
        for (var entry : node.inputMap().entrySet()) {
            if (!context.contains(entry.getValue())) continue;
            String[] path = entry.getKey().split("\\.", -1);
            Map<String, Object> target = config;
            for (int i = 0; i < path.length; i++) {
                if (!path[i].matches("[A-Za-z_][A-Za-z0-9_]*")) throw componentFailure(node, null);
                if (i == path.length - 1) target.put(path[i], PlainJsonValues.mutableCopy(context.get(entry.getValue())));
                else {
                    Object child = target.computeIfAbsent(path[i], ignored -> new LinkedHashMap<String, Object>());
                    if (!(child instanceof Map<?, ?>)) throw componentFailure(node, null);
                    @SuppressWarnings("unchecked") var next = (Map<String, Object>) child;
                    target = next;
                }
            }
        }
        return config;
    }

    private static void applyResultMappings(
            CompiledNode node,
            Object localValue,
            DefaultExecutionContext staged
    ) {
        Map<String, Object> resolved = new LinkedHashMap<>();
        for (Map.Entry<String, String> mapping : node.outputMap().entrySet()) {
            Object mapped = resultValue(localValue, mapping.getKey());
            if (mapped == MISSING_RESULT_VALUE || resolved.containsKey(mapping.getValue())) {
                throw componentFailure(node, null);
            }
            resolved.put(mapping.getValue(), PlainJsonValues.immutableCopy(mapped));
        }
        Object configuredTarget = node.config().get("targetPath");
        if (configuredTarget != null) {
            if (!(configuredTarget instanceof String target) || target.isBlank()
                    || resolved.containsKey(target)) {
                throw componentFailure(node, null);
            }
            resolved.put(target, PlainJsonValues.immutableCopy(localValue));
        }
        try {
            rejectOverlappingTargets(resolved.keySet());
        } catch (IllegalArgumentException failure) {
            throw componentFailure(node, null);
        }
        try {
            for (Map.Entry<String, Object> mapping : resolved.entrySet()) {
                staged.set(mapping.getKey(), mapping.getValue());
            }
        } catch (RuntimeFailure failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw componentFailure(node, failure);
        }
    }

    private static RuntimeFailure verifiedRetryableComponentFailure(
            RuntimeFailure failure,
            CompiledNode node
    ) {
        if (!ErrorCodes.COMPONENT_FAILED.equals(failure.code()) || !failure.error().retryable()) {
            return null;
        }
        return new RuntimeFailure(new ExecutionError(
                ErrorCodes.COMPONENT_FAILED,
                COMPONENT_MESSAGE,
                node.sourceNodeId(),
                node.componentCode(),
                ErrorCategory.COMPONENT,
                true,
                Map.of(),
                List.of()
        ), failure);
    }

    private static RuntimeFailure componentFailure(CompiledNode node, Throwable cause) {
        ExecutionError error = new ExecutionError(
                ErrorCodes.COMPONENT_FAILED,
                COMPONENT_MESSAGE,
                node.sourceNodeId(),
                node.componentCode(),
                ErrorCategory.COMPONENT,
                false,
                Map.of(),
                List.of()
        );
        return cause == null ? new RuntimeFailure(error) : new RuntimeFailure(error, cause);
    }

    private static RuntimeFailure timeoutFailure(CompiledNode node, Throwable cause) {
        return new RuntimeFailure(new ExecutionError(
                ErrorCodes.RUNTIME_TIMEOUT,
                TIMEOUT_MESSAGE,
                node.sourceNodeId(),
                null,
                ErrorCategory.TIMEOUT,
                false,
                Map.of(),
                List.of()
        ), cause);
    }

    private static final class AttemptTimeout extends RuntimeException {
        private AttemptTimeout() {
            super(TIMEOUT_MESSAGE, null, false, false);
        }
    }

    private static final class MutableExecutionContext implements MutableContext {
        private final ExecutionContext delegate;

        private MutableExecutionContext(ExecutionContext delegate) {
            this.delegate = Objects.requireNonNull(delegate, "delegate");
        }

        @Override
        public Object get(String path) {
            return delegate.get(path);
        }

        @Override
        public <T> T get(String path, Class<T> type) {
            return delegate.get(path, type);
        }

        @Override
        public boolean contains(String path) {
            return delegate.contains(path);
        }

        @Override
        public void set(String path, Object value) {
            delegate.set(path, value);
        }
    }
}
