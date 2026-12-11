/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.compile.CompiledNode;
import com.yicore.runtime.context.ContextPath;
import com.yicore.runtime.context.DefaultExecutionContext;
import com.yicore.runtime.error.ErrorCategory;
import com.yicore.runtime.error.ExecutionError;
import com.yicore.runtime.error.RuntimeFailure;
import com.yicore.runtime.trace.TraceEventType;
import com.yicore.runtime.value.CanonicalJsonSize;
import com.yicore.runtime.value.PlainJsonValues;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static com.yicore.runtime.execute.RuntimeExecutionSupport.INTERNAL_MESSAGE;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.MISSING_RESULT_VALUE;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.defaultContext;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.emit;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.event;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.executionState;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.internalFailure;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.rejectOverlappingTargets;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.resultValue;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.safeInstant;

final class InvocationMappingSupport {
    private InvocationMappingSupport() {
    }

    static Map<String, Object> resolveInput(
            CompiledNode node,
            NodeExecutionContext context
    ) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("input", new LinkedHashMap<String, Object>());
        try {
            for (Map.Entry<String, String> mapping : new TreeMap<>(node.inputMap()).entrySet()) {
                if (node.type() == com.yicore.runtime.ir.NodeType.COMPONENT_REF
                        && !context.context().contains(mapping.getValue())) continue;
                ContextPath path = ContextPath.parse("input." + mapping.getKey());
                path.set(root, PlainJsonValues.immutableCopy(context.context().get(mapping.getValue())));
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> input = (Map<String, Object>) root.get("input");
            return PlainJsonValues.immutableMapCopy(input);
        } catch (RuntimeFailure failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new RuntimeFailure(internalFailure(INTERNAL_MESSAGE, node.sourceNodeId()), failure);
        }
    }

    static void applyOutput(
            CompiledNode node,
            Object output,
            NodeExecutionContext context,
            String failureCode,
            ErrorCategory category,
            String message
    ) {
        if (node.outputMap().isEmpty()) {
            return;
        }
        DefaultExecutionContext parent = defaultContext(context, node.sourceNodeId());
        DefaultExecutionContext staged = DefaultExecutionContext.branch(
                parent.snapshot(), node.sourceNodeId() + "-output", 0);
        Map<String, Object> resolved = new LinkedHashMap<>();
        try {
            for (Map.Entry<String, String> mapping : new TreeMap<>(node.outputMap()).entrySet()) {
                Object value = invocationOutputValue(output, mapping.getKey(), node.type() == com.yicore.runtime.ir.NodeType.COMPONENT_REF);
                if (value == MISSING_RESULT_VALUE || resolved.containsKey(mapping.getValue())) {
                    throw new IllegalArgumentException("Invocation output mapping is invalid");
                }
                resolved.put(mapping.getValue(), PlainJsonValues.immutableCopy(value));
            }
            rejectOverlappingTargets(resolved.keySet());
            for (Map.Entry<String, Object> mapping : resolved.entrySet()) {
                staged.set(mapping.getKey(), mapping.getValue());
            }
        } catch (RuntimeFailure failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw invocationFailure(node, failureCode, category, message, failure);
        }
        context.budget().checkContextSize(
                CanonicalJsonSize.utf8Bytes(
                        executionState(staged, context.nodeResults()), node.sourceNodeId()),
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
                Map.of("mappingCount", resolved.size()),
                null
        ));
    }

    private static Object invocationOutputValue(Object output, String sourcePath, boolean component) {
        if (component) {
            if ("output".equals(sourcePath)) return output;
            var path = ContextPath.parse("output." + sourcePath);
            var root = Map.of("output", output);
            return path.contains(root) ? path.get(root) : MISSING_RESULT_VALUE;
        }
        return resultValue(output, sourcePath);
    }

    private static RuntimeFailure invocationFailure(
            CompiledNode node,
            String code,
            ErrorCategory category,
            String message,
            Throwable cause
    ) {
        return new RuntimeFailure(new ExecutionError(
                code,
                message,
                node.sourceNodeId(),
                null,
                category,
                false,
                Map.of(),
                List.of()
        ), cause);
    }
}
