/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.compile;

import com.yicore.runtime.context.ContextMergeStrategyRegistry;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.ir.NodeDefinition;
import com.yicore.runtime.ir.NodeType;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class NodeCompileHandlerRegistryTest {
    @Test
    void registersEveryNodeTypeAndRoutesToItsUniqueHandler() {
        List<NodeCompileHandler> handlers = completeHandlers();

        NodeCompileHandlerRegistry registry = new NodeCompileHandlerRegistry(handlers);

        DefaultRuntimeCompiler compiler = new DefaultRuntimeCompiler(
                CompilerFixture.registry(), (code, version) -> null, new SemanticHasher(),
                ContextMergeStrategyRegistry.empty(), registry);
        assertEquals(NodeType.values().length, registry.size());
        for (NodeCompileHandler handler : handlers) {
            assertSame(handler, registry.handler(handler.type()));
            NodeDefinition node = handler.type() == NodeType.COMPONENT_REF
                    ? new com.fasterxml.jackson.databind.ObjectMapper().convertValue(Map.of(
                        "id", "ref", "type", "COMPONENT_REF",
                        "componentRef", Map.of("code", "example", "version", "1")), NodeDefinition.class)
                    : CompilerFixture.node("node-" + handler.type(), handler.type());
            assertEquals(handler.type(), compiler.compile(
                    CompilerFixture.document("chain", "1", node)).root().type());
        }
    }

    @Test
    void rejectsDuplicateAndMissingTypes() {
        List<NodeCompileHandler> duplicate = completeHandlers();
        duplicate.add(new TestHandler(NodeType.IF));
        assertThrows(IllegalArgumentException.class,
                () -> new NodeCompileHandlerRegistry(duplicate));

        List<NodeCompileHandler> missing = completeHandlers();
        missing.removeIf(handler -> handler.type() == NodeType.SCRIPT);
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> new NodeCompileHandlerRegistry(missing));
        assertEquals("Missing compile handlers: [SCRIPT]", failure.getMessage());
    }

    @Test
    void rejectsNullCollectionsHandlersTypesAndLookups() {
        assertThrows(IllegalArgumentException.class,
                () -> new NodeCompileHandlerRegistry(null));
        assertThrows(IllegalArgumentException.class,
                () -> new NodeCompileHandlerRegistry(Arrays.asList((NodeCompileHandler) null)));
        assertThrows(IllegalArgumentException.class,
                () -> new NodeCompileHandlerRegistry(List.of(new TestHandler(null))));

        NodeCompileHandlerRegistry registry = new NodeCompileHandlerRegistry(completeHandlers());
        assertThrows(IllegalArgumentException.class, () -> registry.handler(null));
    }

    @Test
    void sanitizesHandlerFailures() {
        List<NodeCompileHandler> handlers = completeHandlers();
        handlers.removeIf(handler -> handler.type() == NodeType.IF);
        handlers.add(new NodeCompileHandler() {
            @Override
            public NodeType type() { return NodeType.IF; }

            @Override
            public CompiledNode compile(NodeDefinition source, NodeCompileContext context) {
                throw new IllegalArgumentException("internal handler detail");
            }
        });
        DefaultRuntimeCompiler compiler = new DefaultRuntimeCompiler(
                CompilerFixture.registry(), (code, version) -> null, new SemanticHasher(),
                ContextMergeStrategyRegistry.empty(), new NodeCompileHandlerRegistry(handlers));
        CompileException failure = assertThrows(CompileException.class,
                () -> compiler.compile(CompilerFixture.document(
                        "chain", "1", CompilerFixture.node("root", NodeType.IF))));
        assertEquals(ErrorCodes.COMPILE_SCHEMA, failure.code());
        assertEquals("Invalid YiCore IR document", failure.getMessage());
        assertNull(failure.report().errors().getFirst().nodeId());
    }

    private static List<NodeCompileHandler> completeHandlers() {
        List<NodeCompileHandler> handlers = new ArrayList<>();
        for (NodeType type : NodeType.values()) {
            handlers.add(new TestHandler(type));
        }
        return handlers;
    }

    private record TestHandler(NodeType type) implements NodeCompileHandler {
        @Override
        public CompiledNode compile(NodeDefinition source, NodeCompileContext context) {
            assertEquals(type, source.type());
            return context.nodeFactory().createLeaf(source, null, null);
        }
    }
}
