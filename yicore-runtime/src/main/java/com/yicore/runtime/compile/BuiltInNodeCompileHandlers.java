/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.compile;

import com.yicore.runtime.component.ComponentKind;
import com.yicore.runtime.condition.ConditionExpression;
import com.yicore.runtime.condition.SwitchSelector;
import com.yicore.runtime.context.ContextPath;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.ir.MergePolicy;
import com.yicore.runtime.ir.NodeDefinition;
import com.yicore.runtime.ir.NodeType;
import com.yicore.runtime.ir.VariableDefinition;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static com.yicore.runtime.compile.CompilerValidationSupport.failure;
import static com.yicore.runtime.compile.CompilerValidationSupport.require;
import static com.yicore.runtime.compile.CompilerValidationSupport.requireText;
import static com.yicore.runtime.compile.CompilerValidationSupport.safeJson;
import static com.yicore.runtime.compile.CompilerValidationSupport.trimToNull;
import static com.yicore.runtime.compile.CompilerValidationSupport.validateHandlerShape;

final class BuiltInNodeCompileHandlers {
    private static final String DEFAULT_WHEN_MODE = "ALL";
    private static final String DEFAULT_FAILURE_POLICY = "FAIL_FAST";
    private static final Set<String> WHEN_MODES = Set.of("ALL", "ANY", "FIRST_COMPLETED");
    private static final Set<String> FAILURE_POLICIES = Set.of("FAIL_FAST", "WAIT_ALL");

    private BuiltInNodeCompileHandlers() {
    }

    static List<NodeCompileHandler> handlers() {
        return List.of(
                handler(NodeType.COMPONENT, BuiltInNodeCompileHandlers::compileComponent),
                handler(NodeType.THEN, BuiltInNodeCompileHandlers::compileThen),
                handler(NodeType.WHEN, BuiltInNodeCompileHandlers::compileWhen),
                handler(NodeType.IF, BuiltInNodeCompileHandlers::compileIf),
                handler(NodeType.SWITCH, BuiltInNodeCompileHandlers::compileSwitch),
                handler(NodeType.FOR, BuiltInNodeCompileHandlers::compileFor),
                handler(NodeType.WHILE, BuiltInNodeCompileHandlers::compileWhile),
                handler(NodeType.ITERATOR, BuiltInNodeCompileHandlers::compileIterator),
                handler(NodeType.PRE, BuiltInNodeCompileHandlers::compilePre),
                handler(NodeType.TRY, BuiltInNodeCompileHandlers::compileTry),
                handler(NodeType.BREAK, (source, context) -> context.terminalNodes()
                        .compileBreak(source, context.loopTargetId())),
                handler(NodeType.SCRIPT, (source, context) -> context.terminalNodes().compileScript(source)),
                handler(NodeType.COMPONENT_REF, (source, context) -> context.resolveComponent(source)),
                handler(NodeType.HALT, (source, context) -> context.terminalNodes().compileHalt(source))
        );
    }

    private static NodeCompileHandler handler(NodeType type, Compiler compiler) {
        return new BuiltInHandler(type, compiler);
    }

    private static CompiledNode compileComponent(NodeDefinition source, NodeCompileContext context) {
        String code = requireText(source.component(), ErrorCodes.COMPILE_SCHEMA,
                "COMPONENT requires component code", source.id());
        CompiledNodeFactory.ComponentBinding snapshot = context.componentSnapshots().get(code);
        require(snapshot != null, ErrorCodes.COMPILE_REFERENCE,
                "Component not found: '" + code + "'", source.id());
        return context.nodeFactory().createLeaf(source, snapshot, null);
    }

    private static CompiledNode compileThen(NodeDefinition source, NodeCompileContext context) {
        List<CompiledNode> children = context.compileChildren(source.children());
        return context.nodeFactory().createContainer(source, source.type(), children, null, null, null, null,
                Map.of(), null, null, null);
    }

    private static CompiledNode compileWhen(NodeDefinition source, NodeCompileContext context) {
        require(!source.children().isEmpty(), ErrorCodes.COMPILE_SCHEMA,
                "WHEN requires at least one child", source.id());
        String mode = defaultedEnum(source.whenMode(), DEFAULT_WHEN_MODE, WHEN_MODES,
                "WHEN mode", source.id());
        String failurePolicy = defaultedEnum(source.failurePolicy(), DEFAULT_FAILURE_POLICY, FAILURE_POLICIES,
                "WHEN failurePolicy", source.id());
        List<CompiledNode> children = context.compileChildren(source.children());
        validateParallelWrites(children, context.variables(), source.id());
        return context.nodeFactory().createContainer(source, source.type(), children, null, null, null, null,
                Map.of(), null, mode, failurePolicy);
    }

    private static CompiledNode compileIf(NodeDefinition source, NodeCompileContext context) {
        boolean hasComponent = source.condition() != null;
        boolean hasExpression = source.config().containsKey(ConditionConfigParser.EXPRESSION_KEY);
        require(hasComponent != hasExpression, ErrorCodes.COMPILE_SCHEMA,
                "IF requires exactly one condition representation", source.id());
        require(source.thenBranch() != null, ErrorCodes.COMPILE_SCHEMA, "IF requires thenBranch", source.id());
        CompiledNode condition = hasComponent ? context.compile(source.condition()) : null;
        if (condition != null) {
            requireCondition(condition, "IF", source.id());
        }
        ConditionExpression expression = hasExpression
                ? parseExpression(source.config().get(ConditionConfigParser.EXPRESSION_KEY), source.id())
                : null;
        CompiledNode thenBranch = context.compile(source.thenBranch());
        CompiledNode elseBranch = context.compileOptional(source.elseBranch());
        CompiledNode compiled = context.nodeFactory().createContainer(source, source.type(), List.of(), null,
                condition, thenBranch, elseBranch, Map.of(), null, null, null);
        return context.nodeFactory().withConditionData(compiled, expression, null,
                withoutConfigKey(source.config(), ConditionConfigParser.EXPRESSION_KEY));
    }

    private static CompiledNode compileSwitch(NodeDefinition source, NodeCompileContext context) {
        boolean hasComponent = source.condition() != null;
        boolean hasSelector = source.config().containsKey(ConditionConfigParser.SELECTOR_KEY);
        require(hasComponent != hasSelector, ErrorCodes.COMPILE_SCHEMA,
                "SWITCH requires exactly one selector representation", source.id());
        require(!source.cases().isEmpty() || source.defaultCase() != null, ErrorCodes.COMPILE_SCHEMA,
                "SWITCH requires cases or default", source.id());
        CompiledNode selectorComponent = hasComponent ? context.compile(source.condition()) : null;
        if (selectorComponent != null) {
            require(selectorComponent.componentKind() == ComponentKind.SWITCH,
                    ErrorCodes.COMPILE_SCHEMA, "SWITCH selector must be a SWITCH component", source.id());
        }
        SwitchSelector selector = hasSelector
                ? parseSelector(source.config().get(ConditionConfigParser.SELECTOR_KEY), source.id())
                : null;
        Map<String, CompiledNode> cases = new LinkedHashMap<>();
        for (Map.Entry<String, NodeDefinition> entry : source.cases().entrySet()) {
            String key = requireExactText(entry.getKey(), ErrorCodes.COMPILE_SCHEMA,
                    "SWITCH case key is required", source.id());
            require(!cases.containsKey(key), ErrorCodes.COMPILE_SCHEMA,
                    "Duplicate SWITCH case '" + key + "'", source.id());
            require(entry.getValue() != null, ErrorCodes.COMPILE_SCHEMA,
                    "SWITCH case body is required", source.id());
            cases.put(key, context.compile(entry.getValue()));
        }
        CompiledNode defaultCase = context.compileOptional(source.defaultCase());
        CompiledNode compiled = context.nodeFactory().createContainer(source, source.type(), List.of(), null,
                selectorComponent, null, null, cases, defaultCase, null, null);
        return context.nodeFactory().withConditionData(compiled, null, selector,
                withoutConfigKey(source.config(), ConditionConfigParser.SELECTOR_KEY));
    }

    private static CompiledNode compileFor(NodeDefinition source, NodeCompileContext context) {
        require(source.times() != null, ErrorCodes.COMPILE_SCHEMA, "FOR requires times", source.id());
        Object times = safeJson(source.times(), source.id());
        require(times instanceof Number || times instanceof String string && !string.isBlank(),
                ErrorCodes.COMPILE_SCHEMA, "FOR times must be a number or path", source.id());
        if (times instanceof Number number) {
            require(isNonNegativeInteger(number) && fitsInt(number), ErrorCodes.COMPILE_SCHEMA,
                    "FOR times must be a non-negative integer within range", source.id());
        } else {
            validateSafePath((String) times, "FOR times", source.id());
        }
        CompiledNode body = context.requireBody(source, source.id());
        return context.nodeFactory().createContainer(source, source.type(), List.of(), body, null, null, null,
                Map.of(), null, null, null);
    }

    private static CompiledNode compileWhile(NodeDefinition source, NodeCompileContext context) {
        boolean hasComponent = source.condition() != null;
        boolean hasExpression = source.config().containsKey(ConditionConfigParser.EXPRESSION_KEY);
        require(hasComponent != hasExpression, ErrorCodes.COMPILE_SCHEMA,
                "WHILE requires exactly one condition representation", source.id());
        CompiledNode condition = hasComponent
                ? context.compileWithLoopTarget(source.condition(), source.id())
                : null;
        if (condition != null) {
            requireCondition(condition, "WHILE", source.id());
        }
        ConditionExpression expression = hasExpression
                ? parseExpression(source.config().get(ConditionConfigParser.EXPRESSION_KEY), source.id())
                : null;
        CompiledNode body = context.requireBody(source, source.id());
        CompiledNode compiled = context.nodeFactory().createContainer(source, source.type(), List.of(), body,
                condition, null, null, Map.of(), null, null, null);
        return context.nodeFactory().withConditionData(compiled, expression, null,
                withoutConfigKey(source.config(), ConditionConfigParser.EXPRESSION_KEY));
    }

    private static CompiledNode compileIterator(NodeDefinition source, NodeCompileContext context) {
        String iterablePath = requireText(source.iterablePath(), ErrorCodes.COMPILE_SCHEMA,
                "ITERATOR requires iterablePath", source.id());
        validateSafePath(iterablePath, "ITERATOR iterablePath", source.id());
        validateAlias(source.itemVar(), "itemVar", source.id());
        validateAlias(source.indexVar(), "indexVar", source.id());
        require(source.itemVar() == null || source.indexVar() == null
                        || !source.itemVar().trim().equals(source.indexVar().trim()),
                ErrorCodes.COMPILE_SCHEMA, "ITERATOR aliases must be distinct", source.id());
        CompiledNode body = context.requireBody(source, source.id());
        return context.nodeFactory().createContainer(source, source.type(), List.of(), body, null, null, null,
                Map.of(), null, null, null);
    }

    private static CompiledNode compilePre(NodeDefinition source, NodeCompileContext context) {
        require(source.children().size() == 1 && source.body() != null, ErrorCodes.COMPILE_SCHEMA,
                "PRE requires exactly one child and a body", source.id());
        List<CompiledNode> children = context.compileChildren(source.children());
        CompiledNode body = context.compile(source.body());
        return context.nodeFactory().createContainer(source, source.type(), children, body, null, null, null,
                Map.of(), null, null, null);
    }

    private static CompiledNode compileTry(NodeDefinition source, NodeCompileContext context) {
        require(source.body() != null, ErrorCodes.COMPILE_SCHEMA, "TRY requires body", source.id());
        validateHandlerShape(source.catchBody(), source.catchMatch(), source.catchAs(),
                source.finallyBody(), source.id());
        CompiledNode body = context.compile(source.body());
        CompiledNode catchBody = context.compileOptional(source.catchBody());
        CompiledNode finallyBody = context.compileOptional(source.finallyBody());
        return context.nodeFactory().createNode(
                source.id(), NodeType.TRY, List.of(), body, null, null, null, Map.of(), null,
                catchBody, finallyBody, source.catchMatch(), trimToNull(source.catchAs()), null,
                null, source.config(), source.resilience(), null, null, null, null, null, null,
                null, null, null, source.inputMap(), source.outputMap(), null, null,
                null, null, source.extensions()
        );
    }

    private static void validateParallelWrites(
            List<CompiledNode> children,
            Map<String, VariableDefinition> variables,
            String nodeId
    ) {
        List<BranchWrite> previousWrites = new ArrayList<>();
        for (int childIndex = 0; childIndex < children.size(); childIndex++) {
            for (String path : children.get(childIndex).writePaths()) {
                for (BranchWrite previous : previousWrites) {
                    if (previous.branchIndex() != childIndex && ContextPath.overlaps(previous.path(), path)) {
                        boolean exactPath = previous.path().equals(path);
                        VariableDefinition variable = exactPath ? variables.get(path) : null;
                        MergePolicy policy = variable == null ? MergePolicy.REJECT : variable.mergePolicy();
                        require(exactPath && policy != MergePolicy.REJECT,
                                ErrorCodes.COMPILE_WRITE_CONFLICT,
                                "Parallel branches write conflicting paths '"
                                        + previous.path() + "' and '" + path + "'", nodeId);
                    }
                }
                previousWrites.add(new BranchWrite(path, childIndex));
            }
        }
    }

    private static void requireCondition(CompiledNode condition, String owner, String nodeId) {
        require(condition.componentKind() == ComponentKind.CONDITION,
                ErrorCodes.COMPILE_SCHEMA, owner + " condition must be a CONDITION component", nodeId);
    }

    private static ConditionExpression parseExpression(Object raw, String nodeId) {
        try {
            return ConditionConfigParser.expression(raw);
        } catch (RuntimeException failure) {
            throw failure(ErrorCodes.COMPILE_SCHEMA, "Invalid embedded condition expression", nodeId, failure);
        }
    }

    private static SwitchSelector parseSelector(Object raw, String nodeId) {
        try {
            return ConditionConfigParser.selector(raw);
        } catch (RuntimeException failure) {
            throw failure(ErrorCodes.COMPILE_SCHEMA, "Invalid embedded SWITCH selector", nodeId, failure);
        }
    }

    private static Map<String, Object> withoutConfigKey(Map<String, Object> config, String key) {
        if (config == null || config.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> copy = new LinkedHashMap<>(config);
        copy.remove(key);
        return copy;
    }

    private static String defaultedEnum(
            String value,
            String defaultValue,
            Set<String> allowed,
            String name,
            String nodeId
    ) {
        String normalized = value == null ? defaultValue : value.trim().toUpperCase(Locale.ROOT);
        require(allowed.contains(normalized), ErrorCodes.COMPILE_SCHEMA, name + " is invalid", nodeId);
        return normalized;
    }

    private static boolean isNonNegativeInteger(Number number) {
        try {
            return new java.math.BigDecimal(number.toString()).stripTrailingZeros().scale() <= 0
                    && new java.math.BigDecimal(number.toString()).signum() >= 0;
        } catch (NumberFormatException exception) {
            return false;
        }
    }

    private static boolean fitsInt(Number number) {
        try {
            new java.math.BigDecimal(number.toString()).intValueExact();
            return true;
        } catch (ArithmeticException | NumberFormatException exception) {
            return false;
        }
    }

    private static void validateSafePath(String path, String name, String nodeId) {
        try {
            com.yicore.runtime.context.SafeContextPath.parse(path);
        } catch (RuntimeException failure) {
            throw failure(ErrorCodes.COMPILE_SCHEMA, name + " must be a safe context path", nodeId, failure);
        }
    }

    private static void validateAlias(String alias, String name, String nodeId) {
        if (alias == null) {
            return;
        }
        String normalized = requireText(alias, ErrorCodes.COMPILE_SCHEMA,
                "ITERATOR " + name + " must not be blank", nodeId);
        require(normalized.matches("[A-Za-z_][A-Za-z0-9_]*"), ErrorCodes.COMPILE_SCHEMA,
                "ITERATOR alias must be one loop-scope identifier", nodeId);
        require(!Set.of("item", "index", "number").contains(normalized), ErrorCodes.COMPILE_SCHEMA,
                "ITERATOR alias cannot replace built-in loop values", nodeId);
    }

    private static String requireExactText(String value, String code, String message, String nodeId) {
        require(value != null && !value.isBlank(), code, message, nodeId);
        return value;
    }

    @FunctionalInterface
    private interface Compiler {
        CompiledNode compile(NodeDefinition source, NodeCompileContext context);
    }

    private record BuiltInHandler(NodeType type, Compiler compiler) implements NodeCompileHandler {
        @Override
        public CompiledNode compile(NodeDefinition source, NodeCompileContext context) {
            return compiler.compile(source, context);
        }
    }

    private record BranchWrite(String path, int branchIndex) {
    }
}
