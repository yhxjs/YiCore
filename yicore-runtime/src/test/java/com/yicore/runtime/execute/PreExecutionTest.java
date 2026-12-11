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
import com.yicore.runtime.component.VoidResult;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.ir.ChainDefinition;
import com.yicore.runtime.ir.NodeDefinition;
import com.yicore.runtime.ir.NodeType;
import com.yicore.runtime.trace.TraceSink;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PreExecutionTest {
    private static final Instant NOW = Instant.parse("2026-07-28T10:00:00Z");

    @Test
    void executesCompiledPreChildBeforeBodyAndSharesContext() {
        List<String> calls = new ArrayList<>();
        MutableComponentRegistry components = registry(
                component("pre", request -> {
                    calls.add("pre");
                    request.vars().set("vars.prepared", "ready");
                    return VoidResult.INSTANCE;
                }),
                component("body", request -> {
                    calls.add("body:" + request.vars().get("vars.prepared"));
                    request.vars().set("output.result", "done");
                    return VoidResult.INSTANCE;
                })
        );
        TreeChainRuntime runtime = runtime(components);
        CompiledChain chain = runtime.compile(definition(preNode(
                "root",
                componentNode("pre-node", "pre"),
                componentNode("body-node", "body")
        )));

        ExecutionResult result = runtime.execute(chain, Map.of(), options());

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(List.of("pre", "body:ready"), calls);
        assertEquals(Map.of("result", "done"), result.output());
        assertEquals(List.of("root", "pre-node", "body-node"), result.trace().stream()
                .filter(event -> event.type() == com.yicore.runtime.trace.TraceEventType.NODE_STARTED)
                .map(com.yicore.runtime.trace.TraceEvent::nodeId)
                .toList());
    }

    @Test
    void stopsBeforeBodyWhenPreChildFails() {
        AtomicInteger bodyCalls = new AtomicInteger();
        MutableComponentRegistry components = registry(
                component("pre", request -> {
                    throw new IllegalStateException("pre failed internally");
                }),
                component("body", request -> {
                    bodyCalls.incrementAndGet();
                    return VoidResult.INSTANCE;
                })
        );
        TreeChainRuntime runtime = runtime(components);
        CompiledChain chain = runtime.compile(definition(preNode(
                "root",
                componentNode("pre-node", "pre"),
                componentNode("body-node", "body")
        )));

        ExecutionResult result = runtime.execute(chain, Map.of(), options());

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.COMPONENT_FAILED, result.error().code());
        assertEquals("pre-node", result.error().nodeId());
        assertEquals(0, bodyCalls.get());
    }

    @Test
    void propagatesBodyFailureAfterSuccessfulPreChild() {
        List<String> calls = new ArrayList<>();
        MutableComponentRegistry components = registry(
                component("pre", request -> {
                    calls.add("pre");
                    return VoidResult.INSTANCE;
                }),
                component("body", request -> {
                    calls.add("body");
                    throw new IllegalStateException("body failed internally");
                })
        );
        TreeChainRuntime runtime = runtime(components);
        CompiledChain chain = runtime.compile(definition(preNode(
                "root",
                componentNode("pre-node", "pre"),
                componentNode("body-node", "body")
        )));

        ExecutionResult result = runtime.execute(chain, Map.of(), options());

        assertEquals(List.of("pre", "body"), calls);
        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.COMPONENT_FAILED, result.error().code());
        assertEquals("body-node", result.error().nodeId());
    }

    private static ExecutionOptions options() {
        return new ExecutionOptions(
                null,
                TraceSink.noop(), new CancellationSource(), Clock.fixed(NOW, ZoneOffset.UTC), null, null);
    }

    private static TreeChainRuntime runtime(MutableComponentRegistry components) {
        return new TreeChainRuntime(
                new DefaultRuntimeCompiler(components, (code, version) -> null),
                components,
                () -> "execution-1"
        );
    }

    private static MutableComponentRegistry registry(RuntimeComponent... components) {
        MutableComponentRegistry registry = new MutableComponentRegistry();
        for (RuntimeComponent component : components) {
            registry.register(component);
        }
        return registry;
    }

    private static RuntimeComponent component(String code, ThrowingExecution execution) {
        ComponentContract contract = new ComponentContract(Set.of(), Set.of(), Map.of());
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
                return contract;
            }

            @Override
            public ComponentResult execute(ComponentRequest request) throws Exception {
                return execution.execute(request);
            }
        };
    }

    private static ChainDefinition definition(NodeDefinition root) {
        return new ChainDefinition("chain", "Chain", "1", root, List.of());
    }

    private static NodeDefinition preNode(
            String id,
            NodeDefinition pre,
            NodeDefinition body
    ) {
        return new NodeDefinition(id, NodeType.PRE, null, List.of(pre), body, null, null, null,
                Map.of(), null, null, null, List.of(), null, null, Map.of(), null, null, null, null,
                null, null, null, Map.of(), Map.of(), null, null, null, null, Map.of(), null);
    }

    private static NodeDefinition componentNode(String id, String component) {
        return new NodeDefinition(id, NodeType.COMPONENT, null, List.of(), null, null, null, null,
                Map.of(), null, null, null, List.of(), null, component, Map.of(), null, null, null, null,
                null, null, null, Map.of(), Map.of(), null, null, null, null, Map.of(), null);
    }

    @FunctionalInterface
    private interface ThrowingExecution {
        ComponentResult execute(ComponentRequest request) throws Exception;
    }
}
