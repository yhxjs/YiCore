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
import com.yicore.runtime.ir.ResiliencePolicy;
import com.yicore.runtime.ir.UiMetadata;
import com.yicore.runtime.trace.TraceSink;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class ResilienceTestSupport {
    static final Instant NOW = Instant.parse("2026-07-29T01:00:00Z");

    private ResilienceTestSupport() {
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

    static TreeChainRuntime runtime(MutableComponentRegistry components) {
        return new TreeChainRuntime(
                new DefaultRuntimeCompiler(components, (code, version) -> null),
                components,
                () -> "resilience-execution"
        );
    }

    static CompiledChain compile(MutableComponentRegistry components, NodeDefinition root) {
        return compile(components, root, ExecutionLimits.defaults());
    }

    static CompiledChain compile(
            MutableComponentRegistry components,
            NodeDefinition root,
            ExecutionLimits limits
    ) {
        return new DefaultRuntimeCompiler(components, (code, version) -> null).compile(new IrDocument(
                "1.1",
                new ChainDefinition("resilience-chain", "Resilience Chain", "1", root, List.of()),
                limits,
                UiMetadata.empty()
        ));
    }

    static ExecutionOptions options() {
        return options(Clock.fixed(NOW, ZoneOffset.UTC), new CancellationSource(), TraceSink.noop());
    }

    static ExecutionOptions options(Clock clock, CancellationSource cancellation, TraceSink traceSink) {
        return new ExecutionOptions(null, traceSink, cancellation, clock, null, null);
    }

    static ExecutionLimits limitsWithTimeout(long timeoutMs) {
        ExecutionLimits defaults = ExecutionLimits.defaults();
        return new ExecutionLimits(
                timeoutMs, defaults.maxIterations(), defaults.maxParallelism(), defaults.maxDepth(),
                defaults.maxNodeExecutions(), defaults.maxContextBytes()
        );
    }

    static NodeDefinition componentNode(String id, String component) {
        return componentNode(id, component, null);
    }

    static NodeDefinition componentNode(String id, String component, ResiliencePolicy resilience) {
        return node(id, NodeType.COMPONENT, List.of(), null, null, null, null,
                List.of(), null, component, resilience, null, null, null, null);
    }

    static NodeDefinition thenNode(String id, NodeDefinition... children) {
        return node(id, NodeType.THEN, List.of(children), null, null, null, null,
                List.of(), null, null, null, null, null, null, null);
    }

    static NodeDefinition tryNode(
            String id,
            NodeDefinition body,
            NodeDefinition catchBody,
            List<String> catchMatch,
            String catchAs,
            NodeDefinition finallyBody
    ) {
        return node(id, NodeType.TRY, List.of(), body, catchBody, finallyBody, catchAs,
                catchMatch, null, null, null, null, null, null, null);
    }

    static NodeDefinition forNode(String id, int times, NodeDefinition body) {
        return node(id, NodeType.FOR, List.of(), body, null, null, null,
                List.of(), null, null, null, times, null, null, null);
    }

    static NodeDefinition breakNode(String id) {
        return node(id, NodeType.BREAK, List.of(), null, null, null, null,
                List.of(), null, null, null, null, null, null, null);
    }

    static NodeDefinition haltNode(String id, String status) {
        return node(id, NodeType.HALT, List.of(), null, null, null, null,
                List.of(), null, null, null, null, null, status, "stop");
    }

    private static NodeDefinition node(
            String id,
            NodeType type,
            List<NodeDefinition> children,
            NodeDefinition body,
            NodeDefinition catchBody,
            NodeDefinition finallyBody,
            String catchAs,
            List<String> catchMatch,
            Map<String, Object> config,
            String component,
            ResiliencePolicy resilience,
            Object times,
            String iterablePath,
            String haltStatus,
            String haltMessage
    ) {
        return new NodeDefinition(
                id, type, null, children, body, null, null, null, Map.of(), null,
                catchBody, finallyBody, catchMatch, catchAs, component,
                config == null ? Map.of() : config, resilience, null, null, times,
                iterablePath, null, null, Map.of(), Map.of(),
                haltStatus, haltMessage, null, null, Map.of(), null
        );
    }

    @FunctionalInterface
    interface Execution {
        ComponentResult execute(ComponentRequest request) throws Exception;
    }
}
