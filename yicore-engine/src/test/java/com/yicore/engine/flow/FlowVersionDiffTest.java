/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import com.yicore.runtime.ir.ExecutionLimits;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static com.yicore.engine.flow.FlowDocument.*;

class FlowVersionDiffTest {
    @Test
    void ignoresLayoutAndCollectionOrdering() {
        FlowDocument base = document(List.of(node("start", "START", 10, 20), node("end", "END", 30, 40)),
                List.of(new Edge("e1", "start", "end", "NEXT")), Map.of("type", "object"), null);
        FlowDocument target = document(List.of(node("end", "END", 600, 300), node("start", "START", 500, 100)),
                List.of(new Edge("e1", "start", "end", "NEXT")), Map.of("type", "object"), null);

        var diff = FlowVersionDiff.compare(1, 2, base, target);

        assertTrue(diff.nodeChanges().isEmpty());
        assertTrue(diff.edgeChanges().isEmpty());
        assertFalse(diff.outputContractChanged());
    }

    @Test
    void reportsOnlyIdentifiersAndChangeKinds() {
        FlowDocument base = document(List.of(node("start", "START", 0, 0), node("map", "MAP", 0, 0)),
                List.of(new Edge("route", "start", "map", "NEXT")), Map.of("type", "object"), null);
        Node updated = new Node("map", "Map", "MAP", 100, 200, null, null,
                Map.of(), null, null, null, null, null, null, Map.of("privateValue", "old"), null,
                null, null, null, null, null);
        FlowDocument target = document(List.of(node("start", "START", 0, 0), updated, node("end", "END", 0, 0)),
                List.of(new Edge("route", "start", "end", "NEXT")), Map.of("type", "object"), null);

        var diff = FlowVersionDiff.compare(1, 2, base, target);

        assertEquals(List.of(new FlowVersionDiff.NodeChange("end", "ADDED", null, "END", List.of()),
                new FlowVersionDiff.NodeChange("map", "UPDATED", "MAP", "MAP", List.of("步骤名称", "能力配置"))), diff.nodeChanges());
        assertEquals(List.of(new FlowVersionDiff.EdgeChange("route", "UPDATED")), diff.edgeChanges());
        assertFalse(diff.toString().contains("privateValue"));
        assertFalse(diff.toString().contains("old"));
    }

    @Test
    void identifiesChangedComponentVersionAndFieldMappingWithoutValues() {
        Binding beforeBinding = new Binding("INPUT", null, null, List.of("customer", "age"), false,
                null, List.of(), null);
        Binding afterBinding = new Binding("INPUT", null, null, List.of("customer", "riskAge"), false,
                null, List.of(), null);
        Node beforeNode = new Node("eligibility", "Eligibility", "COMPONENT", 0, 0, "eligibility", 1,
                Map.of("age", beforeBinding), null, null, null, null, null, null, Map.of(), null,
                null, null, null, null, null);
        Node afterNode = new Node("eligibility", "Eligibility", "COMPONENT", 0, 0, "eligibility", 2,
                Map.of("age", afterBinding), null, null, null, null, null, null, Map.of(), null,
                null, null, null, null, null);
        FlowDocument base = document(List.of(beforeNode), List.of(), Map.of("type", "object"), null);
        FlowDocument target = document(List.of(afterNode), List.of(), Map.of("type", "object"), null);

        var diff = FlowVersionDiff.compare(1, 2, base, target);

        assertEquals(List.of("组件及版本", "字段映射"), diff.nodeChanges().getFirst().changedParts());
        assertFalse(diff.toString().contains("riskAge"));
    }

    @Test
    void findsChangesInsideLoopBodiesAndContracts() {
        FlowDocument baseBody = document(List.of(node("bodyStart", "START", 0, 0), node("bodyEnd", "END", 0, 0)),
                List.of(new Edge("bodyRoute", "bodyStart", "bodyEnd", "NEXT")), Map.of("type", "object"), null);
        FlowDocument targetBody = document(List.of(node("bodyStart", "START", 20, 20), node("bodyEnd", "END", 0, 0),
                        node("bodyMap", "MAP", 0, 0)),
                List.of(new Edge("bodyRoute", "bodyStart", "bodyEnd", "NEXT")), Map.of("type", "object"), null);
        Node beforeLoop = loopNode(baseBody);
        Node afterLoop = loopNode(targetBody);
        FlowDocument base = document(List.of(beforeLoop), List.of(), Map.of("type", "object"), null);
        FlowDocument target = document(List.of(afterLoop), List.of(), Map.of("type", "string"), new ExecutionLimits(100, 2, 1, 1, 10, 1000));

        var diff = FlowVersionDiff.compare(4, 5, base, target);

        assertFalse(diff.inputContractChanged());
        assertTrue(diff.outputContractChanged());
        assertTrue(diff.limitsChanged());
        assertEquals(List.of(new FlowVersionDiff.NodeChange("bodyMap", "ADDED", null, "MAP", List.of()),
                new FlowVersionDiff.NodeChange("loop", "UPDATED", "FOR", "FOR", List.of("循环设置"))), diff.nodeChanges());
    }

    @Test
    void reportsFieldLevelContractChangesWithoutReturningSchemaValues() {
        Map<String, Object> beforeInput = Map.of("type", "object", "properties", Map.of(
                "age", Map.of("type", "integer", "x-sensitive", true)), "required", List.of("age"));
        Map<String, Object> afterInput = Map.of("type", "object", "properties", Map.of(
                "age", Map.of("type", "number", "x-sensitive", false),
                "tier", Map.of("type", "string", "enum", List.of("privateValue"))), "required", List.of("tier"));
        FlowDocument base = new FlowDocument("2.0", beforeInput, Map.of("type", "object"), List.of(), List.of(), null);
        FlowDocument target = new FlowDocument("2.0", afterInput, Map.of("type", "object"), List.of(), List.of(), null);

        var diff = FlowVersionDiff.compare(1, 2, base, target);

        assertEquals(List.of(
                new FlowVersionDiff.ContractFieldChange("age", "UPDATED", "integer", "number", true, false, true, false),
                new FlowVersionDiff.ContractFieldChange("tier", "ADDED", null, "string", false, true, false, false)),
                diff.inputFieldChanges());
        assertFalse(diff.toString().contains("privateValue"));
    }

    private static FlowDocument document(List<Node> nodes, List<Edge> edges, Map<String, Object> output, ExecutionLimits limits) {
        return new FlowDocument("2.0", Map.of("type", "object"), output, nodes, edges, limits);
    }

    private static Node node(String id, String kind, double x, double y) {
        return new Node(id, id, kind, x, y, null, null, Map.of(), null, null, null, null, null,
                null, null, null, null, null, null, null, null);
    }

    private static Node loopNode(FlowDocument body) {
        return new Node("loop", "Loop", "FOR", 0, 0, null, null, Map.of(), null, null, null, null,
                null, null, null, null, new Loop(null, null, 2, body), null, null, null, null);
    }
}
