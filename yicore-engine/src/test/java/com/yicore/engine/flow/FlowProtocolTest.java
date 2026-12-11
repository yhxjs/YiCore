/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import static org.assertj.core.api.Assertions.*;

class FlowProtocolTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final Map<String, Object> object = Map.of("type", "object");
    private FlowDocument document(Map<String, Object> schema, List<?> nodes) {
        return mapper.convertValue(Map.of("documentVersion", "2.0", "inputSchema", schema, "outputSchema", object, "nodes", nodes, "edges", List.of()), FlowDocument.class);
    }
    @Test void rejectsInvalidRecursiveDraftContractsBeforePersistence() {
        for (var schema : List.of(Map.<String, Object>of("type", "array"),
                Map.<String, Object>of("type", "object", "properties", Map.of("rows", Map.of("type", "array"))),
                Map.<String, Object>of("type", List.of("null")),
                Map.<String, Object>of("type", "string", "default", 1))) {
            assertThatThrownBy(() -> FlowProtocol.require(document(schema, List.of()))).isInstanceOf(IllegalArgumentException.class);
        }
    }
    @Test void validatesNestedTransformOperandsAndLoopDocuments() {
        var badBinding = Map.of("kind", "INPUT", "steps", List.of(Map.of("function", "JSON_GET", "version", 1, "schema", Map.of("type", "array"))));
        var badOperand = Map.of("kind", "INPUT", "steps", List.of(Map.of("function", "ADD", "version", 1, "operand", badBinding)));
        for (var extra : List.of(Map.<String, Object>of("inputSchema", Map.of("type", "array")),
                Map.<String, Object>of("inputs", Map.of("a", Map.of("kind", "OBJECT", "fields", Map.of("b", badOperand)))),
                Map.<String, Object>of("selector", badBinding),
                Map.<String, Object>of("condition", Map.of("logic", "NOT", "children", List.of(Map.of("logic", "RULE", "left", badBinding)))),
                Map.<String, Object>of("collection", Map.of("source", badBinding)),
                Map.<String, Object>of("loop", Map.of("body", document(Map.of("type", "array"), List.of()))))) {
            var node = new java.util.LinkedHashMap<String, Object>(Map.of("id", "n", "kind", "MAP", "name", "node", "x", 0, "y", 0));
            node.putAll(extra);
            assertThatThrownBy(() -> FlowProtocol.require(document(object, List.of(node)))).isInstanceOf(IllegalArgumentException.class);
        }
    }
    @Test void allowsIncompleteDraftsAndLiteralSchemaShapedBusinessData() {
        var node = Map.of("id", "n", "kind", "MAP", "name", "node", "x", 0, "y", 0, "inputs", Map.of("a", Map.of("kind", "CONSTANT", "value", Map.of("schema", Map.of("type", "array")))));
        assertThatCode(() -> FlowProtocol.require(document(object, List.of(node)))).doesNotThrowAnyException();
    }
}
