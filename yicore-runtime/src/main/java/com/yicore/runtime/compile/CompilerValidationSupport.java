/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.compile;

import com.yicore.runtime.component.ComponentDescriptor;
import com.yicore.runtime.component.ComponentRegistry;
import com.yicore.runtime.component.RuntimeComponent;
import com.yicore.runtime.context.ContextMergeStrategyRegistry;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.ir.ExecutionLimits;
import com.yicore.runtime.ir.IrDocument;
import com.yicore.runtime.ir.NodeDefinition;
import com.yicore.runtime.ir.NodeType;
import com.yicore.runtime.ir.ResiliencePolicy;
import com.yicore.runtime.ir.VariableDefinition;
import com.yicore.runtime.value.PlainJsonValues;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class CompilerValidationSupport {
    private static final String SCHEMA_VERSION = "1.1";

    private CompilerValidationSupport() {
    }

    static Map<String, CompiledNodeFactory.ComponentBinding> snapshotComponents(ComponentRegistry components) {
        Collection<ComponentRegistry.EntrySnapshot> entries;
        try {
            entries = components.entriesSnapshot();
        } catch (RuntimeException exception) {
            throw failure(ErrorCodes.COMPILE_COMPONENT_DUPLICATE,
                    "Component registry snapshot is invalid", null, exception);
        }
        if (entries == null) {
            throw failure(ErrorCodes.COMPILE_COMPONENT_DUPLICATE,
                    "Component registry snapshot is required", null);
        }
        Map<String, CompiledNodeFactory.ComponentBinding> snapshots = new LinkedHashMap<>();
        for (ComponentRegistry.EntrySnapshot entry : entries) {
            ComponentDescriptor descriptor = entry == null ? null : entry.descriptor();
            RuntimeComponent component = entry == null ? null : entry.component();
            if (descriptor == null || component == null || descriptor.code() == null
                    || snapshots.containsKey(descriptor.code())) {
                throw failure(ErrorCodes.COMPILE_COMPONENT_DUPLICATE,
                        "Duplicate component descriptor", null);
            }
            snapshots.put(descriptor.code(), new CompiledNodeFactory.ComponentBinding(
                    descriptor.code(), descriptor.kind(), descriptor.contract(), component
            ));
        }
        return Collections.unmodifiableMap(snapshots);
    }

    static void validateDocument(IrDocument document, ContextMergeStrategyRegistry mergeStrategies) {
        require(document != null, ErrorCodes.COMPILE_SCHEMA, "IR document is required", null);
        require(com.yicore.runtime.ir.IrCodec.supportedSchema(document.schemaVersion()), ErrorCodes.COMPILE_SCHEMA,
                "Unsupported YiCore IR schemaVersion", null);
        require(document.chain() != null, ErrorCodes.COMPILE_SCHEMA, "Chain definition is required", null);
        requireText(document.chain().code(), ErrorCodes.COMPILE_SCHEMA, "Chain code is required", null);
        requireText(document.chain().version(), ErrorCodes.COMPILE_SCHEMA, "Chain version is required", null);
        require(document.chain().root() != null, ErrorCodes.COMPILE_SCHEMA, "Chain root is required", null);
        VariableContractValidator.validate(document.chain().variables(), mergeStrategies);
    }

    static List<VariableDefinition> immutableVariables(List<VariableDefinition> variables) {
        List<VariableDefinition> copies = new ArrayList<>(variables.size());
        for (VariableDefinition variable : variables) {
            copies.add(new VariableDefinition(
                    variable.path(), variable.type(), variable.direction(), variable.required(),
                    safeJson(variable.defaultValue(), null), variable.mergePolicy(),
                    variable.customStrategy(), variable.description()
            ));
        }
        return List.copyOf(copies);
    }

    static void validateLimits(ExecutionLimits limits) {
        require(limits != null, ErrorCodes.COMPILE_SCHEMA, "Execution limits are required", null);
        ExecutionLimits maximum = ExecutionLimits.hardMax();
        positiveWithin(limits.timeoutMs(), maximum.timeoutMs(), "timeoutMs");
        positiveWithin(limits.maxIterations(), maximum.maxIterations(), "maxIterations");
        positiveWithin(limits.maxParallelism(), maximum.maxParallelism(), "maxParallelism");
        positiveWithin(limits.maxDepth(), maximum.maxDepth(), "maxDepth");
        positiveWithin(limits.maxNodeExecutions(), maximum.maxNodeExecutions(), "maxNodeExecutions");
        positiveWithin(limits.maxContextBytes(), maximum.maxContextBytes(), "maxContextBytes");
    }

    static void validateResilience(ResiliencePolicy resilience, String nodeId) {
        if (resilience == null) {
            return;
        }
        require(resilience.timeoutMs() >= 0, ErrorCodes.COMPILE_SCHEMA,
                "resilience timeoutMs must not be negative", nodeId);
        require(resilience.maxRetries() >= 0, ErrorCodes.COMPILE_SCHEMA,
                "resilience maxRetries must not be negative", nodeId);
        require(resilience.retryIntervalMs() >= 0, ErrorCodes.COMPILE_SCHEMA,
                "resilience retryIntervalMs must not be negative", nodeId);
    }

    static void validateHandlerShape(
            NodeDefinition catchBody,
            List<String> catchMatch,
            String catchAs,
            NodeDefinition finallyBody,
            String nodeId
    ) {
        boolean hasCatchBody = catchBody != null;
        boolean hasMatch = catchMatch != null && !catchMatch.isEmpty();
        boolean hasAlias = catchAs != null && !catchAs.isBlank();
        require(hasCatchBody || finallyBody != null, ErrorCodes.COMPILE_SCHEMA,
                "TRY requires catch or finally", nodeId);
        require(hasCatchBody == hasMatch && hasCatchBody == hasAlias, ErrorCodes.COMPILE_SCHEMA,
                "TRY catch requires body, match, and alias together", nodeId);
        if (hasMatch) {
            for (String match : catchMatch) {
                requireText(match, ErrorCodes.COMPILE_SCHEMA, "TRY catch match must not be blank", nodeId);
            }
        }
        require(!hasHandlers(finallyBody), ErrorCodes.COMPILE_SCHEMA,
                "FINALLY body cannot declare catch/finally handlers", nodeId);
    }

    static void rejectUnexpectedFields(NodeDefinition node, String nodeId) {
        NodeType type = node.type();
        if (type != NodeType.THEN && type != NodeType.WHEN && type != NodeType.PRE) {
            require(node.children().isEmpty(), ErrorCodes.COMPILE_SCHEMA,
                    type + " does not accept children", nodeId);
        }
        if (type != NodeType.FOR && type != NodeType.WHILE && type != NodeType.ITERATOR
                && type != NodeType.PRE && type != NodeType.TRY) {
            require(node.body() == null, ErrorCodes.COMPILE_SCHEMA,
                    type + " does not accept body", nodeId);
        }
        if (type != NodeType.IF && type != NodeType.SWITCH && type != NodeType.WHILE) {
            require(node.condition() == null, ErrorCodes.COMPILE_SCHEMA,
                    type + " does not accept condition", nodeId);
        }
        if (type != NodeType.IF) {
            require(node.thenBranch() == null && node.elseBranch() == null, ErrorCodes.COMPILE_SCHEMA,
                    type + " does not accept IF branches", nodeId);
        }
        if (type != NodeType.SWITCH) {
            require(node.cases().isEmpty() && node.defaultCase() == null, ErrorCodes.COMPILE_SCHEMA,
                    type + " does not accept SWITCH cases", nodeId);
        }
        if (type != NodeType.TRY) {
            require(!hasHandlers(node), ErrorCodes.COMPILE_SCHEMA,
                    type + " handler normalization failed", nodeId);
        }
        if (type != NodeType.COMPONENT) {
            require(node.component() == null, ErrorCodes.COMPILE_SCHEMA,
                    type + " does not accept component", nodeId);
        }
        if (type != NodeType.FOR) {
            require(node.times() == null, ErrorCodes.COMPILE_SCHEMA,
                    type + " does not accept times", nodeId);
        }
        if (type != NodeType.ITERATOR) {
            require(node.iterablePath() == null && node.itemVar() == null && node.indexVar() == null,
                    ErrorCodes.COMPILE_SCHEMA, type + " does not accept iterator fields", nodeId);
        }
        if (type != NodeType.COMPONENT_REF) {
            require(node.componentRef() == null, ErrorCodes.COMPILE_SCHEMA, "Unexpected component reference", nodeId);
        } else {
            require(node.componentRef() != null && node.config().isEmpty(), ErrorCodes.COMPILE_SCHEMA,
                    "Component reference requires identity and accepts only input/output bindings", nodeId);
        }
        if (type != NodeType.HALT) {
            require(node.haltStatus() == null && node.haltMessage() == null, ErrorCodes.COMPILE_SCHEMA,
                    type + " does not accept HALT fields", nodeId);
        }
        if (type != NodeType.SCRIPT) {
            require(node.language() == null && node.scriptRef() == null, ErrorCodes.COMPILE_SCHEMA,
                    type + " does not accept script fields", nodeId);
        }
    }

    static NodeDefinition stripHandlers(NodeDefinition source) {
        return new NodeDefinition(
                source.id(), source.type(), source.name(), source.children(), source.body(), source.condition(),
                source.thenBranch(), source.elseBranch(), source.cases(), source.defaultCase(), null, null,
                List.of(), null, source.component(), source.config(), source.resilience(), source.whenMode(),
                source.failurePolicy(), source.times(), source.iterablePath(), source.itemVar(), source.indexVar(), source.inputMap(), source.outputMap(), source.haltStatus(),
                source.haltMessage(), source.language(), source.scriptRef(), source.extensions(), source.componentRef()
        );
    }

    static boolean hasHandlers(NodeDefinition node) {
        return node != null && (node.catchBody() != null || node.finallyBody() != null
                || !node.catchMatch().isEmpty() || node.catchAs() != null);
    }

    static Object safeJson(Object value, String nodeId) {
        try {
            return PlainJsonValues.immutableCopy(value);
        } catch (IllegalArgumentException exception) {
            throw failure(ErrorCodes.COMPILE_SCHEMA, "Executable value must be plain JSON", nodeId, exception);
        }
    }

    static String requireText(String value, String code, String message, String nodeId) {
        require(value != null && !value.isBlank(), code, message, nodeId);
        return value.trim();
    }

    static String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    static void require(boolean condition, String code, String message, String nodeId) {
        if (!condition) {
            throw failure(code, message, nodeId);
        }
    }

    static CompileException failure(String code, String message, String nodeId) {
        return new CompileException(new CompileReport(
                List.of(new CompileReport.Diagnostic(code, message, nodeId)), List.of()
        ));
    }

    static CompileException failure(String code, String message, String nodeId, Throwable cause) {
        CompileReport report = new CompileReport(
                List.of(new CompileReport.Diagnostic(code, message, nodeId)), List.of()
        );
        return new CompileException(code, message, cause, report);
    }

    private static void positiveWithin(long value, long maximum, String name) {
        require(value > 0 && value <= maximum, ErrorCodes.COMPILE_SCHEMA,
                name + " must be positive and at or below the canonical hard maximum", null);
    }
}
