/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.compile.CompiledNode;
import com.yicore.runtime.compile.DefaultRuntimeCompiler;
import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.context.ContextMergeStrategyRegistry;
import com.yicore.runtime.ir.ExecutionLimits;
import com.yicore.runtime.ir.NodeType;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class RuntimeNodeHandlerRegistryTest {
    @Test
    void routesEveryNodeTypeToItsExactHandlerInsideTheLifecycle() {
        List<NodeType> calls = new ArrayList<>();
        List<RuntimeNodeHandler> handlers = new ArrayList<>();
        for (NodeType type : NodeType.values()) {
            handlers.add(new RuntimeNodeHandler() {
                @Override
                public Set<NodeType> types() {
                    return Set.of(type);
                }

                @Override
                public Object execute(CompiledNode node, NodeExecutionContext context, int attempt) {
                    assertEquals(type, node.type());
                    assertEquals(1, attempt);
                    calls.add(type);
                    return null;
                }
            });
        }
        RuntimeNodeHandlerRegistry registry = new RuntimeNodeHandlerRegistry(handlers);
        assertEquals(NodeType.values().length, registry.size());
        for (RuntimeNodeHandler handler : handlers) {
            for (NodeType type : handler.types()) assertSame(handler, registry.handler(type));
        }
        MutableComponentRegistry components = new MutableComponentRegistry();
        TreeChainRuntime runtime = new TreeChainRuntime(
                new DefaultRuntimeCompiler(components, (code, version) -> null),
                components,
                null,
                () -> "execution-1",
                ContextMergeStrategyRegistry.empty(),
                registry
        );

        for (NodeType type : NodeType.values()) {
            runtime.execute(chain(type), Map.of(), ExecutionOptions.defaults());
        }

        assertEquals(List.of(NodeType.values()), calls);
    }

    @Test
    void rejectsDuplicateAndMissingTypes() {
        List<RuntimeNodeHandler> duplicate = completeHandlers();
        duplicate.add(new TestHandler(Set.of(NodeType.IF)));
        assertThrows(IllegalArgumentException.class,
                () -> new RuntimeNodeHandlerRegistry(duplicate));

        List<RuntimeNodeHandler> missing = completeHandlers();
        missing.removeIf(handler -> handler.types().contains(NodeType.SCRIPT));
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> new RuntimeNodeHandlerRegistry(missing));
        assertEquals("Missing runtime node handlers: [SCRIPT]", failure.getMessage());
    }

    @Test
    void rejectsNullCollectionsHandlersTypeSetsTypesAndLookups() {
        assertThrows(IllegalArgumentException.class,
                () -> new RuntimeNodeHandlerRegistry(null));
        assertThrows(IllegalArgumentException.class,
                () -> new RuntimeNodeHandlerRegistry(java.util.Arrays.asList((RuntimeNodeHandler) null)));
        assertThrows(IllegalArgumentException.class,
                () -> new RuntimeNodeHandlerRegistry(List.of(new TestHandler(null))));
        assertThrows(IllegalArgumentException.class,
                () -> new RuntimeNodeHandlerRegistry(List.of(new TestHandler(Set.of()))));

        Set<NodeType> nullType = new HashSet<>();
        nullType.add(null);
        assertThrows(IllegalArgumentException.class,
                () -> new RuntimeNodeHandlerRegistry(List.of(new TestHandler(nullType))));

        RuntimeNodeHandlerRegistry registry = new RuntimeNodeHandlerRegistry(completeHandlers());
        assertThrows(IllegalArgumentException.class, () -> registry.handler(null));
    }

    private static List<RuntimeNodeHandler> completeHandlers() {
        List<RuntimeNodeHandler> handlers = new ArrayList<>();
        for (NodeType type : NodeType.values()) {
            handlers.add(new TestHandler(Set.of(type)));
        }
        return handlers;
    }

    private record TestHandler(Set<NodeType> types) implements RuntimeNodeHandler {
        @Override
        public Object execute(CompiledNode node, NodeExecutionContext context, int attempt) {
            return null;
        }
    }

    private static CompiledChain chain(NodeType type) {
        return new CompiledChain(
                "chain-" + type,
                "Chain " + type,
                "1",
                node(type),
                List.of(),
                ExecutionLimits.defaults(),
                "hash"
        );
    }

    private static CompiledNode node(NodeType type) {
        return new CompiledNode(
                "node-" + type, type, List.of(), null, null, null, null, Map.of(), null,
                null, null, List.of(), null, null, null, null, Map.of(), null, null,
                null, null, null, null, null, null, null, null, Map.of(), Map.of(),
                null, null, null, null, Map.of(), Set.of(), Set.of()
                , null, null, null, null);
    }
}
