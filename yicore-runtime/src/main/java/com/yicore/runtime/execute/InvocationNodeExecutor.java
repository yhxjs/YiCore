/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.compile.CompiledNode;
import com.yicore.runtime.context.DefaultExecutionContext;
import com.yicore.runtime.error.ErrorCategory;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.error.ExecutionError;
import com.yicore.runtime.error.RuntimeFailure;
import com.yicore.runtime.ir.NodeType;
import com.yicore.runtime.ir.ResiliencePolicy;
import com.yicore.runtime.script.ScriptExecutionError;
import com.yicore.runtime.script.ScriptExecutionRequest;
import com.yicore.runtime.script.ScriptExecutionResult;
import com.yicore.runtime.trace.TraceEvent;
import com.yicore.runtime.trace.TraceEventType;
import com.yicore.runtime.trace.TraceSink;
import com.yicore.runtime.value.CanonicalJsonSize;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;

import static com.yicore.runtime.execute.RuntimeExecutionSupport.INTERNAL_MESSAGE;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.elapsedMillis;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.emit;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.event;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.executionState;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.haltedFailure;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.internalFailure;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.interruptedAttemptFailure;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.rethrowIfFatal;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.safeInstant;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.statusFor;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.verifiedRuntimeControlFailure;

final class InvocationNodeExecutor implements RuntimeNodeHandler {
    private final NodeExecutor nodeExecutor;

    InvocationNodeExecutor(NodeExecutor nodeExecutor) {
        this.nodeExecutor = Objects.requireNonNull(nodeExecutor, "nodeExecutor");
    }

    @Override
    public Set<NodeType> types() {
        return Set.of(NodeType.COMPONENT_REF, NodeType.SCRIPT);
    }

    @Override
    public Object execute(CompiledNode node, NodeExecutionContext context, int attempt) {
        return switch (node.type()) {
            case COMPONENT_REF -> executeComponentReference(node, context, attempt);
            case SCRIPT -> executeScript(node, context, attempt);
            default -> throw new RuntimeFailure(internalFailure(
                    RuntimeExecutionSupport.UNSUPPORTED_MESSAGE, node.sourceNodeId()));
        };
    }

    private Object executeComponentReference(
            CompiledNode node,
            NodeExecutionContext context,
            int attempt
    ) {
        CompiledChain child = node.childChain();
        if (child == null
                || !Objects.equals(node.chainCode(), child.code())
                || !Objects.equals(node.chainVersion(), child.version())) {
            throw new RuntimeFailure(internalFailure(INTERNAL_MESSAGE, node.sourceNodeId()));
        }
        Map<String, Object> childInput = InvocationMappingSupport.resolveInput(node, context);
        {
            try {
                @SuppressWarnings("unchecked")
                Map<String, Object> normalized = (Map<String, Object>) node.componentInvocation().input().normalizeInput(childInput);
                childInput = normalized;
            } catch (com.yicore.runtime.contract.FieldContractException failure) {
                throw contractFailure(node, "YC-COMPONENT-INPUT", failure);
            }
        }
        String subExecutionId = context.executionId() + ":" + UUID.randomUUID();
        Instant startedAt = safeInstant(context.options().clock());
        DefaultExecutionContext childContext = DefaultVariableInitializer.initialize(
                child.variables(),
                childInput,
                Map.of(
                        "executionId", context.executionId(),
                        "subExecutionId", subExecutionId,
                        "chainCode", child.code(),
                        "chainVersion", child.version(),
                        "startedAt", startedAt.toString()
                )
        );
        var childBudget = context.budget().componentScope(child.limits());
        var childPath = context.budgetPath().componentScope(child.limits().maxDepth());
        var childDeadline = context.deadline();
        {
            var local = com.yicore.runtime.budget.Deadline.after(child.limits().timeout(), context.options().clock());
            if (local.instant().isBefore(childDeadline.instant())) childDeadline = local;
        }
        childBudget.checkContextSize(
                CanonicalJsonSize.utf8Bytes(executionState(childContext, Map.of()), node.sourceNodeId()),
                node.sourceNodeId()
        );
        var frame = new LinkedHashMap<String, Object>();
        frame.put("callId", subExecutionId); frame.put("callNodeId", node.sourceNodeId());
        frame.put("parentChainCode", context.chain().code()); frame.put("parentChainVersion", context.chain().version());
        frame.put("componentCode", node.componentInvocation().code()); frame.put("componentVersion", node.componentInvocation().version());
        TraceSink childTrace = new SubExecutionTraceSink(context.traceSink(), subExecutionId, Map.copyOf(frame));
        NodeExecutionContext childExecution = new NodeExecutionContext(
                context.executionId(),
                child,
                childContext,
                childBudget,
                childPath,
                context.options(),
                childTrace,
                context.components(),
                context.scripts(),
                context.cancellation(),
                childDeadline,
                context.cleanup(),
                context.resources()
        );
        long startedNanos = System.nanoTime();
        emit(childTrace, event(
                TraceEventType.CHAIN_STARTED,
                context.executionId(),
                child,
                null,
                startedAt,
                attempt,
                0,
                Map.of(),
                null
        ));
        try {
            nodeExecutor.execute(child.root(), childExecution);
            emitChildChainFinished(childExecution, startedNanos, ExecutionStatus.SUCCEEDED, null, attempt);
        } catch (HaltSignal signal) {
            ExecutionError error = signal.successful() ? null : haltedFailure(signal);
            emitChildChainFinished(
                    childExecution,
                    startedNanos,
                    signal.successful() ? ExecutionStatus.HALTED : ExecutionStatus.FAILED,
                    error,
                    attempt
            );
            if (!signal.successful()) throw componentFailure(node, false);
            return applyComponentOutput(node, childContext, context);
        } catch (BreakSignal signal) {
            emitChildChainFinished(childExecution, startedNanos, ExecutionStatus.HALTED, null, attempt);
            throw componentFailure(node, false);
        } catch (RuntimeFailure failure) {
            emitChildChainFinished(
                    childExecution, startedNanos, statusFor(failure.error()), failure.error(), attempt);
            {
                // Keep global cancellation/deadline/limit semantics; hide private failure details at this boundary.
                if (Set.of(ErrorCategory.CANCELLED, ErrorCategory.TIMEOUT, ErrorCategory.LIMIT).contains(failure.error().category())) {
                    throw new RuntimeFailure(new ExecutionError(failure.error().code(), "Component execution stopped",
                            node.sourceNodeId(), null, failure.error().category(), false, Map.of(), List.of()));
                }
                throw componentFailure(node, failure.error().retryable());
            }
        }
        return applyComponentOutput(node, childContext, context);
    }

    private static Object applyComponentOutput(CompiledNode node, DefaultExecutionContext child, NodeExecutionContext parent) {
        Object output;
        try { output = node.componentInvocation().output().projectOutput(child.output()); }
        catch (com.yicore.runtime.contract.FieldContractException failure) { throw contractFailure(node, "YC-COMPONENT-OUTPUT", failure); }
        InvocationMappingSupport.applyOutput(node, output, parent, "YC-COMPONENT-OUTPUT", ErrorCategory.COMPONENT,
                "Component output does not match its public contract");
        return output;
    }

    private static RuntimeFailure contractFailure(CompiledNode node, String code, com.yicore.runtime.contract.FieldContractException failure) {
        return new RuntimeFailure(new ExecutionError(code, "Component field contract rejected", node.sourceNodeId(), null,
                ErrorCategory.COMPONENT, false, Map.of("fields", failure.violations().stream()
                .map(v -> Map.of("path", v.path(), "code", v.code())).toList()), List.of()));
    }

    private static RuntimeFailure componentFailure(CompiledNode node, boolean retryable) {
        return new RuntimeFailure(new ExecutionError("YC-COMPONENT-FAILED", "Component execution failed", node.sourceNodeId(),
                null, ErrorCategory.COMPONENT, retryable, Map.of(), List.of()));
    }

    private Object executeScript(CompiledNode node, NodeExecutionContext context, int attempt) {
        if (context.scripts() == null) {
            throw scriptFailure(
                    node,
                    ErrorCodes.SCRIPT_WORKER_START,
                    "Script executor is unavailable",
                    false,
                    Map.of(),
                    null
            );
        }
        long timeoutMs = effectiveScriptTimeout(node, context);
        long maxOutputBytes = context.budget().limits().maxContextBytes();
        ScriptExecutionRequest request;
        try {
            request = new ScriptExecutionRequest(
                    context.executionId() + ":" + node.sourceNodeId() + ":" + attempt + ":" + UUID.randomUUID(),
                    context.executionId(),
                    node.sourceNodeId(),
                    node.language(),
                    node.scriptRef().scriptCode(),
                    node.scriptRef().version(),
                    InvocationMappingSupport.resolveInput(node, context),
                    timeoutMs,
                    maxOutputBytes
            );
        } catch (RuntimeFailure failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw scriptFailure(
                    node, ErrorCodes.SCRIPT_PROTOCOL, "Script request is invalid", false, Map.of(), failure);
        }

        long startedNanos = System.nanoTime();
        Map<String, Object> traceDetails = scriptTraceDetails(node);
        emit(context.traceSink(), event(
                TraceEventType.SCRIPT_PROCESS_STARTED,
                context.executionId(),
                context.chain(),
                node.sourceNodeId(),
                safeInstant(context.options().clock()),
                attempt,
                0,
                traceDetails,
                null
        ));
        try {
            ScriptExecutionResult result;
            try {
                result = ScriptPortInvocation.invoke(
                        () -> context.scripts().execute(request),
                        node,
                        context
                );
            } catch (RuntimeExecutionSupport.AttemptInterrupted failure) {
                throw interruptedAttemptFailure(context, node, failure.getCause());
            } catch (RuntimeExecutionSupport.AttemptInfrastructureFailure failure) {
                throw new RuntimeFailure(
                        internalFailure(INTERNAL_MESSAGE, node.sourceNodeId()), failure.getCause());
            } catch (CancellationException failure) {
                throw interruptedAttemptFailure(context, node, failure);
            } catch (RuntimeFailure failure) {
                RuntimeFailure verifiedControl = verifiedRuntimeControlFailure(failure, context, node);
                if (verifiedControl != null) {
                    throw verifiedControl;
                }
                throw scriptFailure(
                        node, ErrorCodes.SCRIPT_RUNTIME, "Script execution failed", false, Map.of(), failure);
            } catch (Throwable failure) {
                rethrowIfFatal(failure);
                throw scriptFailure(
                        node, ErrorCodes.SCRIPT_RUNTIME, "Script execution failed", false, Map.of(), failure);
            }
            if (result == null) {
                throw scriptFailure(
                        node, ErrorCodes.SCRIPT_PROTOCOL, "Script result is invalid", false, Map.of(), null);
            }
            if (!result.success()) {
                throw scriptFailure(node, result.error());
            }
            long outputBytes = CanonicalJsonSize.utf8Bytes(result.output(), node.sourceNodeId());
            if (outputBytes > maxOutputBytes) {
                throw scriptFailure(
                        node,
                        ErrorCodes.SCRIPT_OUTPUT_LIMIT,
                        "Script output limit exceeded",
                        false,
                        Map.of("actualBytes", outputBytes, "limitBytes", maxOutputBytes),
                        null
                );
            }
            InvocationMappingSupport.applyOutput(
                    node,
                    result.output(),
                    context,
                    ErrorCodes.SCRIPT_PROTOCOL,
                    ErrorCategory.SCRIPT,
                    "Script output mapping failed"
            );
            emitScriptProcessFinished(context, node, attempt, startedNanos, traceDetails, null);
            return result.output();
        } catch (RuntimeFailure failure) {
            emitScriptProcessFinished(
                    context, node, attempt, startedNanos, traceDetails, failure.error());
            throw failure;
        }
    }

    /**
     * SCRIPT 节点的有效超时。
     *
     * <p>正常执行消费 chain deadline，cleanup（TRY.finally）消费该清理阶段共享的
     * deadline；子链、循环及嵌套 finally 都不能为下一次脚本调用重新获得全额预算。
     */
    private static long effectiveScriptTimeout(CompiledNode node, NodeExecutionContext context) {
        long remainingNanos = context.deadline().remaining().toNanos();
        long remainingMs = Math.max(1, (remainingNanos + 999_999) / 1_000_000);
        ResiliencePolicy policy = node.resilience();
        return policy != null && policy.timeoutMs() > 0
                ? Math.min(remainingMs, policy.timeoutMs())
                : remainingMs;
    }

    private static Map<String, Object> scriptTraceDetails(CompiledNode node) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("language", node.language());
        details.put("scriptCode", node.scriptRef().scriptCode());
        details.put("scriptVersion", node.scriptRef().version());
        details.put("functionLibraryVersion", node.scriptRef().functionLibraryVersion());
        return details;
    }

    private static void emitScriptProcessFinished(
            NodeExecutionContext context,
            CompiledNode node,
            int attempt,
            long startedNanos,
            Map<String, Object> baseDetails,
            ExecutionError error
    ) {
        Map<String, Object> details = new LinkedHashMap<>(baseDetails);
        details.put("outcome", error == null ? "SUCCESS" : "FAILED");
        emit(context.traceSink(), event(
                TraceEventType.SCRIPT_PROCESS_FINISHED,
                context.executionId(),
                context.chain(),
                node.sourceNodeId(),
                safeInstant(context.options().clock()),
                attempt,
                elapsedMillis(startedNanos),
                details,
                error
        ));
    }

    private static RuntimeFailure scriptFailure(CompiledNode node, ScriptExecutionError error) {
        return scriptFailure(
                node,
                error.code(),
                error.message(),
                error.retryable(),
                error.details(),
                null
        );
    }

    private static RuntimeFailure scriptFailure(
            CompiledNode node,
            String code,
            String message,
            boolean retryable,
            Map<String, Object> details,
            Throwable cause
    ) {
        ErrorCategory category = ErrorCodes.SCRIPT_TIMEOUT.equals(code)
                ? ErrorCategory.TIMEOUT
                : ErrorCategory.SCRIPT;
        ExecutionError error = new ExecutionError(
                code,
                message,
                node.sourceNodeId(),
                null,
                category,
                retryable,
                details,
                List.of()
        );
        return cause == null ? new RuntimeFailure(error) : new RuntimeFailure(error, cause);
    }

    private static void emitChildChainFinished(
            NodeExecutionContext childExecution,
            long startedNanos,
            ExecutionStatus status,
            ExecutionError error,
            int attempt
    ) {
        emit(childExecution.traceSink(), event(
                TraceEventType.CHAIN_FINISHED,
                childExecution.executionId(),
                childExecution.chain(),
                null,
                safeInstant(childExecution.options().clock()),
                attempt,
                elapsedMillis(startedNanos),
                Map.of("status", status.name()),
                error
        ));
    }

    private static final class SubExecutionTraceSink implements TraceSink {
        private final TraceSink delegate;
        private final String subExecutionId;
        private final Map<String, Object> frame;

        private SubExecutionTraceSink(TraceSink delegate, String subExecutionId, Map<String, Object> frame) {
            this.delegate = Objects.requireNonNull(delegate, "delegate");
            this.subExecutionId = Objects.requireNonNull(subExecutionId, "subExecutionId");
            this.frame = frame;
        }

        @Override
        public void accept(TraceEvent event) {
            Map<String, Object> details = new LinkedHashMap<>(event.details());
            details.putIfAbsent("subExecutionId", subExecutionId);
            var path = new java.util.ArrayList<Object>(); path.add(frame);
            if (details.get("callPath") instanceof List<?> children) path.addAll(children);
            details.put("callPath", path);
            delegate.accept(new TraceEvent(
                    event.sequence(),
                    event.type(),
                    event.executionId(),
                    event.chainCode(),
                    event.chainVersion(),
                    event.nodeId(),
                    event.timestamp(),
                    event.attempt(),
                    event.durationMs(),
                    details,
                    event.error()
            ));
        }
    }
}
