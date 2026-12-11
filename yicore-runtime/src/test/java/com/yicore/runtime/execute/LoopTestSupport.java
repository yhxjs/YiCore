/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.budget.CancellationSource;
import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.compile.DefaultRuntimeCompiler;
import com.yicore.runtime.component.ComponentContract;
import com.yicore.runtime.component.ComponentKind;
import com.yicore.runtime.component.ComponentRequest;
import com.yicore.runtime.component.ComponentResult;
import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.component.RuntimeComponent;
import com.yicore.runtime.ir.ChainDefinition;
import com.yicore.runtime.ir.ExecutionLimits;
import com.yicore.runtime.ir.IrDocument;
import com.yicore.runtime.ir.NodeDefinition;
import com.yicore.runtime.ir.NodeType;
import com.yicore.runtime.ir.UiMetadata;
import com.yicore.runtime.trace.TraceSink;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class LoopTestSupport {
    static final Instant NOW = Instant.parse("2026-07-28T10:00:00Z");

    private LoopTestSupport() {
    }

    static MutableComponentRegistry registry(RuntimeComponent... components) {
        MutableComponentRegistry registry = new MutableComponentRegistry();
        for (RuntimeComponent component : components) {
            registry.register(component);
        }
        return registry;
    }

    static RuntimeComponent action(String code, Execution execution) {
        return component(code, ComponentKind.ACTION, execution);
    }

    static RuntimeComponent component(String code, ComponentKind kind, Execution execution) {
        return new RuntimeComponent() {
            @Override
            public String code() {
                return code;
            }

            @Override
            public ComponentKind kind() {
                return kind;
            }

            @Override
            public ComponentContract contract() {
                return new ComponentContract(Set.of(), Set.of(), Map.of());
            }

            @Override
            public ComponentResult execute(ComponentRequest request) throws Exception {
                return execution.execute(request);
            }
        };
    }

    static TreeChainRuntime runtime(MutableComponentRegistry components) {
        return new TreeChainRuntime(
                new DefaultRuntimeCompiler(components, (code, version) -> null),
                components,
                () -> "execution-1"
        );
    }

    static CompiledChain compile(TreeChainRuntime runtime, NodeDefinition root) {
        return runtime.compile(new ChainDefinition("chain", "Chain", "1", root, List.of()));
    }

    static CompiledChain compile(MutableComponentRegistry components, NodeDefinition root, ExecutionLimits limits) {
        return new DefaultRuntimeCompiler(components, (code, version) -> null).compile(new IrDocument(
                "1.1",
                new ChainDefinition("chain", "Chain", "1", root, List.of()),
                limits,
                UiMetadata.empty()
        ));
    }

    static ExecutionOptions options() {
        return options(new CancellationSource(), fixedClock(), null);
    }

    static ExecutionOptions options(CancellationSource cancellation, Clock clock, ExecutionLimits limits) {
        return new ExecutionOptions(null, TraceSink.noop(), cancellation, clock, null, limits);
    }

    static Clock fixedClock() {
        return Clock.fixed(NOW, ZoneOffset.UTC);
    }

    static NodeDefinition thenNode(String id, NodeDefinition... children) {
        return node(id, NodeType.THEN, List.of(children), null, null, null, null, Map.of(), null,
                null, null, null, null, null, null, null);
    }

    static NodeDefinition componentNode(String id, String code) {
        return node(id, NodeType.COMPONENT, List.of(), null, null, null, null, Map.of(), code,
                null, null, null, null, null, null, null);
    }

    static NodeDefinition forNode(String id, Object times, NodeDefinition body) {
        return node(id, NodeType.FOR, List.of(), body, null, null, null, Map.of(), null,
                times, null, null, null, null, null, null);
    }

    static NodeDefinition whileExpression(String id, Object expression, NodeDefinition body) {
        return node(id, NodeType.WHILE, List.of(), body, null, null, null,
                Map.of("conditionExpression", expression), null,
                null, null, null, null, null, null, null);
    }

    static NodeDefinition whileComponent(String id, NodeDefinition condition, NodeDefinition body) {
        return node(id, NodeType.WHILE, List.of(), body, condition, null, null, Map.of(), null,
                null, null, null, null, null, null, null);
    }

    static NodeDefinition iteratorNode(
            String id,
            String path,
            String itemVar,
            String indexVar,
            NodeDefinition body
    ) {
        return node(id, NodeType.ITERATOR, List.of(), body, null, null, null, Map.of(), null,
                null, path, itemVar, indexVar, null, null, null);
    }

    static NodeDefinition breakNode(String id) {
        return node(id, NodeType.BREAK, List.of(), null, null, null, null, Map.of(), null,
                null, null, null, null, null, null, null);
    }

    static NodeDefinition haltNode(String id, String status, String message) {
        return node(id, NodeType.HALT, List.of(), null, null, null, null, Map.of(), null,
                null, null, null, null, status, message, null);
    }

    static NodeDefinition node(
            String id,
            NodeType type,
            List<NodeDefinition> children,
            NodeDefinition body,
            NodeDefinition condition,
            NodeDefinition thenBranch,
            NodeDefinition elseBranch,
            Map<String, Object> config,
            String component,
            Object times,
            String iterablePath,
            String itemVar,
            String indexVar,
            String haltStatus,
            String haltMessage,
            Map<String, Object> extensions
    ) {
        return new NodeDefinition(
                id, type, null, children, body, condition, thenBranch, elseBranch, Map.of(), null,
                null, null, List.of(), null, component, config, null, null, null, times,
                iterablePath, itemVar, indexVar, Map.of(), Map.of(), haltStatus,
                haltMessage, null, null, extensions == null ? Map.of() : extensions, null
        );
    }

    static Map<String, Object> rule(String leftPath, String operator, Object rightLiteral) {
        return Map.of("logic", "RULE", "rule", Map.of(
                "leftPath", leftPath,
                "operator", operator,
                "rightLiteral", rightLiteral
        ));
    }

    @FunctionalInterface
    interface Execution {
        ComponentResult execute(ComponentRequest request) throws Exception;
    }
}
