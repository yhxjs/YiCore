/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.normalize;

import com.yicore.engine.action.ActionRegistry;
import com.yicore.runtime.condition.ConditionEvaluator;
import com.yicore.runtime.context.DefaultExecutionContext;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class NormalizedConditionConfigTest {
    private final ComponentNodeNormalizer normalizer = new ComponentNodeNormalizer(mock(ActionRegistry.class));

    @Test
    void explicitExpressionsPreserveTypedValuesGroupsAndPaths() {
        var expression = Map.<String, Object>of("logic", "AND", "children", List.of(
                rule("$.input.age", "GE", 18),
                Map.of("logic", "NOT", "children", List.of(rule("$.vars.enabled", "EQ", false)))));
        var node = normalizer.normalize("condition", "conditionJudge", Map.of("expression", expression));
        var config = assertInstanceOf(ConditionJudgeConfig.class, node.typedConfig());
        assertEquals(Map.of("expression", expression), node.canonicalConfig());
        assertTrue(new ConditionEvaluator().evaluate(config.expression(),
                new DefaultExecutionContext(Map.of("age", 21), Map.of("enabled", true), Map.of())));
    }

    @Test
    void rejectsOldConditionFieldsAndImplicitPaths() {
        for (var config : List.<Map<String, Object>>of(
                Map.of("left", "${input.age}", "op", "ge", "right", "18"),
                Map.of("logic", "and", "rules", List.of(Map.of("left", "age", "right", 18))),
                Map.of("expression", rule("$.input.age", "EQ", 18), "flags", Map.of("nullAsEmpty", true)))) {
            assertThrows(ComponentNormalizationException.class,
                    () -> normalizer.normalize("condition", "conditionJudge", config));
        }
        for (String path : List.of("age", "input.age", "${input.age}", "$.output.age", "$.input..age")) {
            assertThrows(ComponentNormalizationException.class,
                    () -> normalizer.normalize("condition", "conditionJudge", Map.of("expression", rule(path, "EQ", 18))));
        }
    }

    @Test
    void conditionValidationKeepsOperandAndResourceLimits() {
        var bothOperands = new LinkedHashMap<>(rule("$.input.age", "EQ", 18));
        bothOperands.put("rightPath", "$.vars.age");
        var oldOperator = rule("$.input.age", "eq", 18);
        for (var expression : List.of(bothOperands, oldOperator,
                Map.of("logic", "AND", "children", List.of()),
                Map.of("logic", "RULE", "leftPath", "$.input.age", "operator", "EQ", "right", 18),
                rule("$.input.code", "MATCHES", "a".repeat(1_025)),
                rule("$.input.age", "EMPTY", 18))) {
            assertThrows(ComponentNormalizationException.class,
                    () -> normalizer.normalize("condition", "conditionJudge", Map.of("expression", expression)));
        }
        Map<String, Object> nested = rule("$.input.age", "EQ", 18);
        for (int i = 0; i < 128; i++) nested = Map.of("logic", "AND", "children", List.of(nested));
        var tooDeep = nested;
        assertThrows(ComponentNormalizationException.class,
                () -> normalizer.normalize("condition", "conditionJudge", Map.of("expression", tooDeep)));
    }

    private static Map<String, Object> rule(String path, String operator, Object value) {
        return Map.of("logic", "RULE", "leftPath", path, "operator", operator, "rightLiteral", value);
    }
}
