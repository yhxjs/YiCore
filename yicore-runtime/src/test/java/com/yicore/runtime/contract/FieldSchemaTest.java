/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.contract;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class FieldSchemaTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void sharedExamplesDefineDefaultsNullProjectionAndFieldFailures() throws Exception {
        try (var stream = getClass().getResourceAsStream("/contracts/field-schema-v1-cases.json")) {
            var examples = json.readValue(stream, new TypeReference<List<Map<String, Object>>>() { });
            for (var example : examples) {
                @SuppressWarnings("unchecked") var definition = (Map<String, Object>) example.get("schema");
                var schema = new FieldSchema(definition);
                if (example.containsKey("error")) {
                    var failure = assertThrows(FieldContractException.class, () -> apply(schema, example), example.get("name").toString());
                    assertTrue(failure.violations().stream().anyMatch(v -> v.code().equals(example.get("error"))), example.get("name").toString());
                } else assertEquals(example.get("expected"), apply(schema, example), example.get("name").toString());
            }
        }
    }

    @Test
    void precisionIsRetainedAndDefaultsDoNotShareMutableState() {
        var schema = new FieldSchema(Map.of("type", "object", "properties", Map.of(
                "amount", Map.of("type", "number", "minimum", new BigDecimal("9007199254740993.01")),
                "tags", Map.of("type", "array", "items", Map.of("type", "string"), "default", List.of("a")))));
        var first = (Map<?, ?>) schema.normalizeInput(Map.of("amount", new BigDecimal("9007199254740993.02")));
        assertEquals(new BigDecimal("9007199254740993.02"), first.get("amount"));
        ((List<?>) first.get("tags")).clear();
        assertEquals(List.of("a"), ((Map<?, ?>) schema.normalizeInput(Map.of())).get("tags"));
    }

    @Test
    void unsupportedOrAmbiguousSchemasAreRejectedBeforeRelease() {
        assertThrows(IllegalArgumentException.class, () -> new FieldSchema(Map.of("type", "object", "$ref", "remote")));
        assertThrows(IllegalArgumentException.class, () -> new FieldSchema(Map.of("type", "array")));
        assertThrows(IllegalArgumentException.class, () -> new FieldSchema(Map.of("type", List.of("number", "string"))));
        assertThrows(IllegalArgumentException.class, () -> new FieldSchema(Map.of("type", "object", "required", List.of("unknown"))));
        assertThrows(IllegalArgumentException.class, () -> new FieldSchema(Map.of("type", "integer", "default", "12")));
    }

    private Object apply(FieldSchema schema, Map<String, Object> example) {
        return "output".equals(example.get("mode")) ? schema.projectOutput(example.get("value")) : schema.normalizeInput(example.get("value"));
    }

    @Test
    void jsonEqualityPreservesPrecisionTypesKeysAndArrayOrder() {
        assertTrue(FieldSchema.equalJson(Map.of("items", List.of(1, Map.of("amount", new BigDecimal("1.50")))),
                Map.of("items", List.of(1L, Map.of("amount", 1.5)))));
        assertTrue(FieldSchema.equalJson(1, new BigDecimal("1.00")));
        assertTrue(FieldSchema.equalJson(null, null));
        assertFalse(FieldSchema.equalJson(new BigDecimal("9007199254740993.01"), new BigDecimal("9007199254740993.02")));
        assertFalse(FieldSchema.equalJson("1", 1));
        assertFalse(FieldSchema.equalJson(List.of(1, 2), List.of(2, 1)));
        assertFalse(FieldSchema.equalJson(List.of(1), List.of(1, 2)));
        assertFalse(FieldSchema.equalJson(Map.of(), java.util.Collections.singletonMap("missing", null)));
        assertFalse(FieldSchema.equalJson(null, 0));
    }
}
