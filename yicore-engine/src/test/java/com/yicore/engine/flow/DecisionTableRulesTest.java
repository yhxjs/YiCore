/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class DecisionTableRulesTest {
    @Test
    void parsesStableIdsAndCreatesSensitiveInputContract() {
        var definition = DecisionTableRules.parse(table("FIRST_MATCH", List.of(
                rule("adult", "GE", 18), rule("minor", "LT", 18))));

        assertEquals(List.of("adult", "minor"), definition.rules().stream().map(DecisionTableRules.Rule::id).toList());
        assertTrue(DecisionTableRules.inputSchema(definition).toString().contains("x-sensitive=true"));
        assertEquals("ELIGIBLE", definition.rules().getFirst().resultCode());
    }

    @Test
    void detectsOverlapsAndRejectsThemForUniqueHitPolicy() {
        var overlapping = table("UNIQUE", List.of(rule("adult", "GE", 18), rule("boundary", "LE", 18)));

        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> DecisionTableRules.parse(overlapping));

        assertTrue(failure.getMessage().contains("不允许规则条件重叠"));
    }

    @Test
    void supportsAllCollectOutputContractAndPerRuleMatching() {
        var definition = DecisionTableRules.parse(table("ALL_COLLECT", List.of(
                rule("adult", "GE", 18), rule("over21", "GE", 21))));
        var input = Map.<String, Object>of("age", 22);

        assertTrue(DecisionTableRules.matches(definition.rules().getFirst(), input, definition.inputColumns()));
        assertTrue(DecisionTableRules.matches(definition.rules().get(1), input, definition.inputColumns()));
        assertEquals("array", DecisionTableRules.outputSchema(definition).get("type"));
    }

    private static Map<String, Object> table(String policy, List<Map<String, Object>> rules) {
        return Map.of("marker", DecisionTableRules.MARKER, "hitPolicy", policy,
                "inputColumns", List.of(Map.of("key", "age", "label", "Age", "type", "integer", "sensitive", true)),
                "outputColumns", List.of(Map.of("key", "eligible", "label", "Eligible", "type", "boolean")),
                "defaultOutputs", Map.of("eligible", false), "rules", rules);
    }

    private static Map<String, Object> rule(String id, String operator, int value) {
        return Map.of("ruleId", id, "conditions", Map.of("age", Map.of("operator", operator, "value", value)),
                "outputs", Map.of("eligible", true), "reason", "eligible", "resultCode", "ELIGIBLE");
    }
}
