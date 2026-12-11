/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.ir;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IrDocumentTest {

    @Test
    void defaultsCollectionsAndCopiesMutableInputs() {
        List<NodeDefinition> children = new ArrayList<>();
        Map<String, NodeDefinition> cases = new HashMap<>();
        List<String> catchMatch = new ArrayList<>(List.of("YC-COMPONENT-*"));
        Map<String, Object> config = new HashMap<>(Map.of("method", "GET"));
        Map<String, String> inputMap = new HashMap<>(Map.of("id", "vars.id"));
        Map<String, String> outputMap = new HashMap<>(Map.of("id", "output.id"));
        Map<String, Object> extensions = new HashMap<>();

        NodeDefinition node = node(children, cases, catchMatch, config, inputMap, outputMap, extensions);

        children.add(emptyNode("child"));
        cases.put("A", emptyNode("case"));
        catchMatch.add("YC-RUNTIME-*");
        config.put("method", "POST");
        inputMap.put("extra", "vars.extra");
        outputMap.put("extra", "output.extra");
        extensions.put("vendor", "changed");

        assertTrue(node.children().isEmpty());
        assertTrue(node.cases().isEmpty());
        assertEquals(List.of("YC-COMPONENT-*"), node.catchMatch());
        assertEquals(Map.of("method", "GET"), node.config());
        assertEquals(Map.of("id", "vars.id"), node.inputMap());
        assertEquals(Map.of("id", "output.id"), node.outputMap());
        assertTrue(node.extensions().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> node.config().put("x", "y"));

        NodeDefinition empty = emptyNode("empty");
        assertTrue(empty.children().isEmpty());
        assertTrue(empty.cases().isEmpty());
        assertTrue(empty.catchMatch().isEmpty());
        assertTrue(empty.config().isEmpty());
        assertTrue(empty.inputMap().isEmpty());
        assertTrue(empty.outputMap().isEmpty());
        assertTrue(empty.extensions().isEmpty());
    }

    @Test
    void copiesDocumentChainAndNestedModelCollections() {
        List<VariableDefinition> variables = new ArrayList<>();
        ChainDefinition chain = new ChainDefinition("chain", "Chain", "1", emptyNode("root"), variables);
        variables.add(new VariableDefinition("vars.total", "number", com.yicore.runtime.ir.VariableDirection.LOCAL, false, null, MergePolicy.SUM, null, null));
        assertTrue(chain.variables().isEmpty());

        Map<String, UiPosition> positions = new HashMap<>(Map.of("root", new UiPosition(1, 2)));
        Map<String, String> notes = new HashMap<>(Map.of("root", "note"));
        List<String> collapsed = new ArrayList<>(List.of("root"));
        List<UiTextAnnotation> annotations = new ArrayList<>(List.of(
                new UiTextAnnotation("annotation:root", "Root note", new UiPosition(3, 4), null)
        ));
        UiMetadata ui = new UiMetadata(positions, notes, collapsed, new UiViewport(0, 0, 1), annotations);
        IrDocument document = new IrDocument("1.1", chain, null, ui);
        positions.put("root", new UiPosition(2, 3));
        notes.put("root", "changed");
        collapsed.add("late");
        annotations.add(new UiTextAnnotation("annotation:late", "Late", new UiPosition(5, 6), null));
        assertEquals(new UiPosition(1, 2), document.ui().positions().get("root"));
        assertEquals("note", document.ui().notes().get("root"));
        assertEquals(List.of("root"), document.ui().collapsedNodeIds());
        assertEquals(List.of("annotation:root"),
                document.ui().annotations().stream().map(UiTextAnnotation::id).toList());
        assertThrows(UnsupportedOperationException.class, () -> document.ui().positions().put("x", new UiPosition(1, 1)));
        assertThrows(UnsupportedOperationException.class, () -> document.ui().annotations().add(
                new UiTextAnnotation("annotation:x", "x", new UiPosition(0, 0), null)));
        assertTrue(new UiMetadata(positions, notes, collapsed, new UiViewport(0, 0, 1), null)
                .annotations().isEmpty());

        Map<String, Object> defaultValue = new HashMap<>(Map.of("amount", 1));
        VariableDefinition variable = new VariableDefinition(
                "vars.order", "object", com.yicore.runtime.ir.VariableDirection.LOCAL, false, defaultValue, MergePolicy.CUSTOM, "orderMerge", null
        );
        defaultValue.put("amount", 2);
        assertEquals(Map.of("amount", 1), variable.defaultValue());
    }

    @Test
    void documentsShallowDefensiveCopyBoundary() {
        Map<String, Object> nestedSettings = new HashMap<>(Map.of("timeout", 1));
        Map<String, Object> config = new HashMap<>(Map.of("settings", nestedSettings));

        NodeDefinition node = node(null, null, null, config, null, null, null);
        config.put("lateTopLevelEntry", true);
        nestedSettings.put("timeout", 2);

        assertFalse(node.config().containsKey("lateTopLevelEntry"));
        assertEquals(Map.of("timeout", 2), node.config().get("settings"));
        assertThrows(UnsupportedOperationException.class, () -> node.config().put("x", "y"));
    }

    @Test
    void providesRequiredDefaultAndHardMaximumLimits() {
        ExecutionLimits defaults = ExecutionLimits.defaults();
        assertEquals(30_000L, defaults.timeoutMs());
        assertEquals(1_000, defaults.maxIterations());
        assertEquals(16, defaults.maxParallelism());
        assertEquals(32, defaults.maxDepth());
        assertEquals(10_000, defaults.maxNodeExecutions());
        assertEquals(10L * 1024 * 1024, defaults.maxContextBytes());
        assertEquals(Duration.ofSeconds(30), defaults.timeout());

        ExecutionLimits explicit = new ExecutionLimits(Duration.ofSeconds(5), 10, 2, 3, 20, 1_024);
        assertEquals(5_000L, explicit.timeoutMs());

        ExecutionLimits hardMax = ExecutionLimits.hardMax();
        assertEquals(600_000L, hardMax.timeoutMs());
        assertEquals(100_000, hardMax.maxIterations());
        assertEquals(128, hardMax.maxParallelism());
        assertEquals(128, hardMax.maxDepth());
        assertEquals(1_000_000, hardMax.maxNodeExecutions());
        assertEquals(100L * 1024 * 1024, hardMax.maxContextBytes());
    }

    @Test
    void rejectsInvalidCoordinatesAndUnsupportedExtensions() {
        assertThrows(IllegalArgumentException.class, () -> new UiPosition(Double.POSITIVE_INFINITY, 0));
        assertThrows(IllegalArgumentException.class, () -> new UiViewport(0, Double.NaN, 1));
        assertThrows(IllegalArgumentException.class, () -> new UiViewport(0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> node(
                null, null, null, null, null, null, Map.of("vendor", "not-allowed")));
    }

    private static NodeDefinition emptyNode(String id) {
        return node(null, null, null, null, null, null, null, id);
    }

    private static NodeDefinition node(
            List<NodeDefinition> children,
            Map<String, NodeDefinition> cases,
            List<String> catchMatch,
            Map<String, Object> config,
            Map<String, String> inputMap,
            Map<String, String> outputMap,
            Map<String, Object> extensions
    ) {
        return node(children, cases, catchMatch, config, inputMap, outputMap, extensions, "node");
    }

    private static NodeDefinition node(
            List<NodeDefinition> children,
            Map<String, NodeDefinition> cases,
            List<String> catchMatch,
            Map<String, Object> config,
            Map<String, String> inputMap,
            Map<String, String> outputMap,
            Map<String, Object> extensions,
            String id
    ) {
        return new NodeDefinition(
                id, NodeType.THEN, null, children, null, null, null, null, cases, null, null, null,
                catchMatch, null, null, config, null, null, null, null, null, null, null,
                inputMap, outputMap, null, null, null, null, extensions, null
        );
    }
}
