/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.compile.CompiledNode;
import com.yicore.runtime.error.ExecutionError;
import com.yicore.runtime.error.RuntimeFailure;
import com.yicore.runtime.ir.NodeType;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static com.yicore.runtime.execute.RuntimeExecutionSupport.INTERNAL_MESSAGE;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.internalFailure;

final class TryNodeHandler implements RuntimeNodeHandler {
    private final NodeExecutor nodeExecutor;

    TryNodeHandler(NodeExecutor nodeExecutor) {
        this.nodeExecutor = Objects.requireNonNull(nodeExecutor, "nodeExecutor");
    }

    @Override
    public Set<NodeType> types() {
        return Set.of(NodeType.TRY);
    }

    @Override
    public Object execute(CompiledNode node, NodeExecutionContext context, int attempt) {
        Object result = null;
        RuntimeFailure primaryFailure = null;
        ControlSignal primaryControl = null;
        try {
            result = executeBody(node, context);
        } catch (ControlSignal signal) {
            primaryControl = signal;
        } catch (RuntimeFailure failure) {
            primaryFailure = failure;
        }

        RuntimeFailure finallyFailure = null;
        ControlSignal finallyControl = null;
        if (node.finallyBody() != null) {
            try {
                nodeExecutor.execute(node.finallyBody(), context.cleanupView());
            } catch (ControlSignal signal) {
                finallyControl = signal;
            } catch (RuntimeFailure failure) {
                finallyFailure = failure;
            }
        }

        if (primaryFailure != null) {
            throw finallyFailure == null ? primaryFailure : suppress(primaryFailure, finallyFailure.error());
        }
        if (primaryControl != null) {
            if (finallyFailure != null) {
                primaryControl.suppress(finallyFailure.error());
            }
            throw primaryControl;
        }
        if (finallyFailure != null) {
            throw finallyFailure;
        }
        if (finallyControl != null) {
            throw finallyControl;
        }
        return result;
    }

    private Object executeBody(CompiledNode node, NodeExecutionContext context) {
        try {
            return nodeExecutor.execute(node.body(), context);
        } catch (RuntimeFailure failure) {
            if (node.catchBody() == null || !matchesAny(node.catchMatch(), failure.code())) {
                throw failure;
            }
            try (AutoCloseable ignored = context.context().pushScope(
                    node.catchAs(), errorScope(failure.error()), true)) {
                return nodeExecutor.execute(node.catchBody(), context);
            } catch (RuntimeFailure | ControlSignal caught) {
                throw caught;
            } catch (Exception scopeFailure) {
                throw new RuntimeFailure(internalFailure(INTERNAL_MESSAGE, node.sourceNodeId()), scopeFailure);
            }
        }
    }

    private static boolean matchesAny(List<String> patterns, String value) {
        for (String pattern : patterns) {
            if (simpleGlobMatches(pattern, value)) {
                return true;
            }
        }
        return false;
    }

    private static boolean simpleGlobMatches(String pattern, String value) {
        int patternIndex = 0;
        int valueIndex = 0;
        int starIndex = -1;
        int starValueIndex = -1;
        while (valueIndex < value.length()) {
            if (patternIndex < pattern.length() && pattern.charAt(patternIndex) == value.charAt(valueIndex)) {
                patternIndex++;
                valueIndex++;
            } else if (patternIndex < pattern.length() && pattern.charAt(patternIndex) == '*') {
                starIndex = patternIndex++;
                starValueIndex = valueIndex;
            } else if (starIndex >= 0) {
                patternIndex = starIndex + 1;
                valueIndex = ++starValueIndex;
            } else {
                return false;
            }
        }
        while (patternIndex < pattern.length() && pattern.charAt(patternIndex) == '*') {
            patternIndex++;
        }
        return patternIndex == pattern.length();
    }

    private static Map<String, Object> errorScope(ExecutionError error) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("code", error.code());
        values.put("message", error.message());
        values.put("nodeId", error.nodeId());
        values.put("componentCode", error.componentCode());
        values.put("category", error.category().name());
        values.put("retryable", error.retryable());
        values.put("details", error.details());
        values.put("suppressedErrors", error.suppressedErrors().stream()
                .map(TryNodeHandler::errorScope)
                .toList());
        return values;
    }

    private static RuntimeFailure suppress(RuntimeFailure primary, ExecutionError suppressedError) {
        ExecutionError error = primary.error();
        List<ExecutionError> suppressed = new ArrayList<>(error.suppressedErrors());
        suppressed.add(suppressedError);
        return new RuntimeFailure(new ExecutionError(
                error.code(),
                error.message(),
                error.nodeId(),
                error.componentCode(),
                error.category(),
                error.retryable(),
                error.details(),
                suppressed
        ), primary);
    }
}
