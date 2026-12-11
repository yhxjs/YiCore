/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.compile.CompiledNode;
import com.yicore.runtime.condition.ConditionEvaluator;
import com.yicore.runtime.condition.SelectorKind;
import com.yicore.runtime.component.BooleanResult;
import com.yicore.runtime.component.ComponentResult;
import com.yicore.runtime.component.SwitchResult;
import com.yicore.runtime.context.SafeContextPath;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.error.ExecutionError;
import com.yicore.runtime.error.RuntimeFailure;
import com.yicore.runtime.ir.NodeType;
import com.yicore.runtime.trace.TraceEventType;

import java.math.BigDecimal;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static com.yicore.runtime.execute.RuntimeExecutionSupport.INTERNAL_MESSAGE;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.UNSUPPORTED_MESSAGE;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.conditionFailure;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.elapsedMillis;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.emit;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.event;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.internalFailure;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.loopFailure;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.rethrowIfFatal;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.safeInstant;

final class ControlFlowNodeExecutor implements RuntimeNodeHandler {
    private final NodeExecutor nodeExecutor;
    private final ConditionEvaluator conditions = new ConditionEvaluator();

    ControlFlowNodeExecutor(NodeExecutor nodeExecutor) {
        this.nodeExecutor = Objects.requireNonNull(nodeExecutor, "nodeExecutor");
    }

    @Override
    public Set<NodeType> types() {
        return EnumSet.of(
                NodeType.PRE,
                NodeType.IF,
                NodeType.SWITCH,
                NodeType.FOR,
                NodeType.WHILE,
                NodeType.ITERATOR
        );
    }

    @Override
    public Object execute(CompiledNode node, NodeExecutionContext context, int attempt) {
        return switch (node.type()) {
            case PRE -> executePre(node, context);
            case IF -> executeIf(node, context);
            case SWITCH -> executeSwitch(node, context);
            case FOR -> executeFor(node, context);
            case WHILE -> executeWhile(node, context);
            case ITERATOR -> executeIterator(node, context);
            default -> throw new RuntimeFailure(internalFailure(UNSUPPORTED_MESSAGE, node.sourceNodeId()));
        };
    }

    private Object executePre(CompiledNode node, NodeExecutionContext context) {
        for (CompiledNode pre : node.children()) {
            nodeExecutor.execute(pre, context);
        }
        return nodeExecutor.execute(node.body(), context);
    }

    private boolean evaluateCondition(CompiledNode owner, NodeExecutionContext context) {
        if (owner.conditionExpression() != null) {
            try {
                return conditions.evaluateRuntime(
                        owner.conditionExpression(),
                        new ReadOnlyExecutionContext(context.context()),
                        context.context().snapshot().values()
                );
            } catch (RuntimeFailure failure) {
                if (ErrorCodes.RUNTIME_CONDITION.equals(failure.code())) {
                    throw conditionFailure(owner.sourceNodeId());
                }
                throw failure;
            }
        }
        CompiledNode condition = owner.condition();
        context.expectResult(condition.sourceNodeId(), BooleanResult.class);
        ComponentResult result = (ComponentResult) nodeExecutor.execute(condition, context);
        return ((BooleanResult) result).value();
    }

    private Object executeIf(CompiledNode node, NodeExecutionContext context) {
        boolean selected = evaluateCondition(node, context);
        CompiledNode branch = selected ? node.thenBranch() : node.elseBranch();
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("decisionType", "IF");
        details.put("conditionSource", node.conditionExpression() == null ? "component" : "expression");
        details.put("conditionResult", selected);
        details.put("selectedBranch", branch == null ? "NO_OP" : selected ? "THEN" : "ELSE");
        if (branch != null) details.put("selectedBranchNodeId", branch.sourceNodeId());
        emitDecision(node, context, details);
        return branch == null ? null : nodeExecutor.execute(branch, context);
    }

    private Object executeFor(CompiledNode node, NodeExecutionContext context) {
        int times = resolveIterationCount(node.times(), context, node.sourceNodeId());
        Object result = null;
        for (int index = 0; index < times; index++) {
            result = executeLoopIteration(node, context, index, null, false);
            if (result == LoopBreak.INSTANCE) {
                return null;
            }
        }
        return result;
    }

    private Object executeWhile(CompiledNode node, NodeExecutionContext context) {
        int index = 0;
        Object result = null;
        while (true) {
            checkLoopControl(context, node.sourceNodeId());
            if (!evaluateCondition(node, context)) {
                return result;
            }
            result = executeLoopIteration(node, context, index++, null, false);
            if (result == LoopBreak.INSTANCE) {
                return null;
            }
        }
    }

    private Object executeIterator(CompiledNode node, NodeExecutionContext context) {
        Object source;
        try {
            source = SafeContextPath.parse(node.iterablePath()).read(context.context().snapshot());
        } catch (RuntimeException failure) {
            throw loopFailure(node.sourceNodeId());
        }
        if (!(source instanceof List<?> items)) {
            throw loopFailure(node.sourceNodeId());
        }
        Object result = null;
        for (int index = 0; index < items.size(); index++) {
            result = executeLoopIteration(node, context, index, items.get(index), true);
            if (result == LoopBreak.INSTANCE) {
                return null;
            }
        }
        return result;
    }

    private Object executeLoopIteration(
            CompiledNode loop,
            NodeExecutionContext context,
            int index,
            Object item,
            boolean includeItem
    ) {
        checkLoopControl(context, loop.sourceNodeId());
        context.budget().consumeIteration(loop.sourceNodeId());
        Map<String, Object> scope = new LinkedHashMap<>();
        scope.put("index", index);
        scope.put("number", index + 1);
        if (includeItem) {
            scope.put("item", item);
            if (loop.itemVar() != null) {
                scope.put(loop.itemVar(), item);
            }
            if (loop.indexVar() != null) {
                scope.put(loop.indexVar(), index);
            }
        }
        long startedNanos = System.nanoTime();
        emitLoopIteration(context, loop.sourceNodeId(), TraceEventType.LOOP_ITERATION_STARTED,
                index, 0, Map.of(), null);
        try (AutoCloseable ignored = context.context().pushScope("loop", scope, true)) {
            Object result = nodeExecutor.execute(loop.body(), context);
            emitLoopIteration(context, loop.sourceNodeId(), TraceEventType.LOOP_ITERATION_FINISHED,
                    index, elapsedMillis(startedNanos), Map.of("outcome", "SUCCESS"), null);
            return result;
        } catch (BreakSignal signal) {
            emitLoopIteration(context, loop.sourceNodeId(), TraceEventType.LOOP_ITERATION_FINISHED,
                    index, elapsedMillis(startedNanos), Map.of("outcome", "BREAK"), null);
            if (loop.sourceNodeId().equals(signal.loopTargetId())) {
                return LoopBreak.INSTANCE;
            }
            throw signal;
        } catch (HaltSignal signal) {
            emitLoopIteration(context, loop.sourceNodeId(), TraceEventType.LOOP_ITERATION_FINISHED,
                    index, elapsedMillis(startedNanos), Map.of("outcome", "HALT"), null);
            throw signal;
        } catch (RuntimeFailure failure) {
            emitLoopIteration(context, loop.sourceNodeId(), TraceEventType.LOOP_ITERATION_FINISHED,
                    index, elapsedMillis(startedNanos), Map.of("outcome", "FAIL"), failure.error());
            throw failure;
        } catch (Throwable failure) {
            rethrowIfFatal(failure);
            ExecutionError error = internalFailure(INTERNAL_MESSAGE, loop.sourceNodeId());
            emitLoopIteration(context, loop.sourceNodeId(), TraceEventType.LOOP_ITERATION_FINISHED,
                    index, elapsedMillis(startedNanos), Map.of("outcome", "FAIL"), error);
            if (failure instanceof RuntimeException runtimeFailure) {
                throw runtimeFailure;
            }
            throw new RuntimeFailure(error, failure);
        }
    }

    private static void checkLoopControl(NodeExecutionContext context, String loopId) {
        if (!context.cleanup()) {
            context.cancellation().throwIfCancelled(loopId);
        }
        context.deadline().throwIfExpired(loopId);
    }

    private static int resolveIterationCount(Object configured, NodeExecutionContext context, String nodeId) {
        Object value = configured;
        if (configured instanceof String path) {
            try {
                value = SafeContextPath.parse(path).read(context.context().snapshot());
            } catch (RuntimeException failure) {
                throw loopFailure(nodeId);
            }
        }
        if (!(value instanceof Number number)) {
            throw loopFailure(nodeId);
        }
        try {
            BigDecimal decimal = new BigDecimal(number.toString()).stripTrailingZeros();
            if (decimal.signum() < 0 || decimal.scale() > 0) {
                throw loopFailure(nodeId);
            }
            return decimal.intValueExact();
        } catch (ArithmeticException | NumberFormatException failure) {
            throw loopFailure(nodeId);
        }
    }

    private static void emitLoopIteration(
            NodeExecutionContext context,
            String loopId,
            TraceEventType type,
            int index,
            long durationMs,
            Map<String, Object> details,
            ExecutionError error
    ) {
        Map<String, Object> eventDetails = new LinkedHashMap<>(details);
        eventDetails.put("index", index);
        eventDetails.put("number", index + 1);
        emit(context.traceSink(), event(type, context.executionId(), context.chain(), loopId,
                safeInstant(context.options().clock()), 1, durationMs, eventDetails, error));
    }

    private Object executeSwitch(CompiledNode node, NodeExecutionContext context) {
        String key;
        if (node.switchSelector() != null) {
            key = node.switchSelector().kind() == SelectorKind.LITERAL
                    ? node.switchSelector().value()
                    : selectorPathValue(node.switchSelector().value(), context, node.sourceNodeId());
        } else {
            CompiledNode selectorComponent = node.condition();
            context.expectResult(selectorComponent.sourceNodeId(), SwitchResult.class);
            ComponentResult result = (ComponentResult) nodeExecutor.execute(selectorComponent, context);
            key = ((SwitchResult) result).value();
        }
        CompiledNode branch = node.cases().get(key);
        boolean defaultSelected = branch == null;
        if (branch == null) {
            branch = node.defaultCase();
        }
        int selectedCaseIndex = -1;
        int caseIndex = 0;
        for (var entry : node.cases().entrySet()) {
            if (entry.getKey().equals(key)) {
                selectedCaseIndex = caseIndex;
                break;
            }
            caseIndex++;
        }
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("decisionType", "SWITCH");
        details.put("selectorSource", node.switchSelector() == null ? "component" : node.switchSelector().kind().name().toLowerCase(java.util.Locale.ROOT));
        details.put("defaultSelected", defaultSelected);
        if (defaultSelected) details.put("selectedBranch", branch == null ? "NO_OP" : "DEFAULT");
        else {
            details.put("selectedCaseIndex", selectedCaseIndex);
            details.put("selectedBranch", "CASE");
        }
        if (branch != null) details.put("selectedBranchNodeId", branch.sourceNodeId());
        emitDecision(node, context, details);
        return branch == null ? null : nodeExecutor.execute(branch, context);
    }

    private static void emitDecision(CompiledNode node, NodeExecutionContext context, Map<String, Object> details) {
        emit(context.traceSink(), event(TraceEventType.DECISION_EVALUATED, context.executionId(), context.chain(),
                node.sourceNodeId(), safeInstant(context.options().clock()), 1, 0, details, null));
    }

    private static String selectorPathValue(String path, NodeExecutionContext context, String nodeId) {
        try {
            Object value = SafeContextPath.parse(path).read(context.context().snapshot());
            if (!(value instanceof String stringValue)) {
                throw conditionFailure(nodeId);
            }
            return stringValue;
        } catch (RuntimeFailure failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw conditionFailure(nodeId);
        }
    }

    private enum LoopBreak {
        INSTANCE
    }

}
