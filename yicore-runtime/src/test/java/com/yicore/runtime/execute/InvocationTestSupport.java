/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.budget.CancellationSource;
import com.yicore.runtime.compile.ChainDefinitionResolver;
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
import com.yicore.runtime.ir.ResiliencePolicy;
import com.yicore.runtime.ir.ScriptReference;
import com.yicore.runtime.ir.UiMetadata;
import com.yicore.runtime.ir.VariableDefinition;
import com.yicore.runtime.script.ScriptExecutorPort;
import com.yicore.runtime.trace.TraceSink;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class InvocationTestSupport {
    static final Instant NOW = Instant.parse("2026-07-29T02:00:00Z");
    static final String EXECUTION_ID = "invocation-execution";

    private InvocationTestSupport() {
    }

    static MutableComponentRegistry registry(RuntimeComponent... components) {
        MutableComponentRegistry registry = new MutableComponentRegistry();
        for (RuntimeComponent component : components) {
            registry.register(component);
        }
        return registry;
    }

    static RuntimeComponent action(String code, Execution execution) {
        return new RuntimeComponent() {
            @Override
            public String code() {
                return code;
            }

            @Override
            public ComponentKind kind() {
                return ComponentKind.ACTION;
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

    static DefaultRuntimeCompiler compiler(
            MutableComponentRegistry components,
            ChainDefinitionResolver resolver
    ) {
        return new DefaultRuntimeCompiler(components, resolver);
    }

    static TreeChainRuntime runtime(
            DefaultRuntimeCompiler compiler,
            MutableComponentRegistry components,
            ScriptExecutorPort scripts
    ) {
        return new TreeChainRuntime(compiler, components, scripts, () -> EXECUTION_ID);
    }

    static CompiledChain compile(DefaultRuntimeCompiler compiler, IrDocument document) {
        return compiler.compile(document);
    }

    static IrDocument document(String code, String version, NodeDefinition root) {
        return document(code, version, root, List.of(), ExecutionLimits.defaults());
    }

    static IrDocument document(
            String code,
            String version,
            NodeDefinition root,
            List<VariableDefinition> variables,
            ExecutionLimits limits
    ) {
        return new IrDocument(
                "1.1",
                new ChainDefinition(code, code, version, root, variables),
                limits,
                UiMetadata.empty()
        );
    }

    static ExecutionOptions options() {
        return new ExecutionOptions(
                null,
                TraceSink.noop(),
                new CancellationSource(),
                Clock.fixed(NOW, ZoneOffset.UTC),
                null,
                null
        );
    }

    static NodeDefinition componentNode(String id, String component) {
        return node(id, NodeType.COMPONENT, List.of(), null, component,
                null, null, Map.of(), Map.of());
    }

    static NodeDefinition thenNode(String id, NodeDefinition... children) {
        return node(id, NodeType.THEN, List.of(children), null, null,
                null, null, Map.of(), Map.of());
    }



    static NodeDefinition scriptNode(
            String id,
            Map<String, String> inputMap,
            Map<String, String> outputMap,
            ResiliencePolicy resilience
    ) {
        return node(id, NodeType.SCRIPT, List.of(), null, null,
                new ScriptReference("price-script", "2.0", "none"),
                resilience, inputMap, outputMap);
    }

    static NodeDefinition haltNode(String id, String status) {
        return new NodeDefinition(
                id, NodeType.HALT, null, List.of(), null, null, null, null, Map.of(), null,
                null, null, List.of(), null, null, Map.of(), null,
                null, null, null, null, null, null,
                Map.of(), Map.of(), status, "stop", null, null, Map.of(), null
        );
    }

    static NodeDefinition whenNode(String id, NodeDefinition... children) {
        return new NodeDefinition(
                id, NodeType.WHEN, null, List.of(children), null, null, null, null, Map.of(), null,
                null, null, List.of(), null, null, Map.of(), null,
                "ALL", "WAIT_ALL", null, null, null, null,
                Map.of(), Map.of(), null, null, null, null, Map.of(), null
        );
    }

    private static NodeDefinition node(
            String id,
            NodeType type,
            List<NodeDefinition> children,
            NodeDefinition body,
            String component,
            ScriptReference scriptReference,
            ResiliencePolicy resilience,
            Map<String, String> inputMap,
            Map<String, String> outputMap
    ) {
        return new NodeDefinition(
                id, type, null, children, body, null, null, null, Map.of(), null,
                null, null, List.of(), null, component, Map.of(), resilience,
                null, null, null, null, null, null,
                inputMap, outputMap, null, null,
                type == NodeType.SCRIPT ? "groovy" : null,
                scriptReference, Map.of(), null
        );
    }

    @FunctionalInterface
    interface Execution {
        ComponentResult execute(ComponentRequest request) throws Exception;
    }
}
