/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class FlowShadowRedactorTest {
    @Test
    void removesSensitiveValuesAtEveryNestedObjectAndArrayLevel() {
        Map<String, Object> schema = Map.of("type", "object", "properties", Map.of(
                "name", Map.of("type", "string"),
                "secret", Map.of("type", "string", "x-sensitive", true),
                "items", Map.of("type", "array", "items", Map.of("type", "object", "properties", Map.of(
                        "code", Map.of("type", "string"),
                        "token", Map.of("type", "string", "x-sensitive", true))))));
        Map<String, Object> input = Map.of("name", "buyer", "secret", "PRIVATE",
                "items", List.of(Map.of("code", "A", "token", "TOKEN")));

        var result = FlowShadowRedactor.remove(input, schema);

        assertEquals(Map.of("name", "buyer", "items", List.of(Map.of("code", "A"))), result.value());
        assertEquals(2, result.removedFields());
        assertFalse(result.value().toString().contains("PRIVATE"));
        assertFalse(result.value().toString().contains("TOKEN"));
    }

    @Test
    void preservesArrayPositionsWhenSensitiveItemsAreRemoved() {
        Map<String, Object> schema = Map.of("type", "array",
                "items", Map.of("type", "string", "x-sensitive", true));

        var result = FlowShadowRedactor.remove(List.of("PRIVATE", "PRIVATE-2"), schema);

        assertEquals(java.util.Arrays.asList(null, null), result.value());
        assertEquals(2, result.removedFields());
    }
}
