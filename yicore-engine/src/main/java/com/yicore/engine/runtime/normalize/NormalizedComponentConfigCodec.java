/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.normalize;

import com.yicore.runtime.condition.ComparisonOperator;
import com.yicore.runtime.condition.ConditionExpression;
import com.yicore.runtime.condition.ConditionLogic;
import com.yicore.runtime.condition.ConditionRule;
import com.yicore.runtime.context.SafeContextPath;
import com.yicore.runtime.value.PlainJsonValues;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
public final class NormalizedComponentConfigCodec {

    public ComponentConfig decode(String componentCode, Map<String, Object> canonicalConfig) {
        Map<String, Object> config = PlainJsonValues.immutableMapCopy(canonicalConfig);
        try {
            return switch (componentCode) {
                case "varAssign" -> new VarAssignConfig(config.get("value"));
                case "conditionJudge" -> new ConditionJudgeConfig(
                        expressionFromPlain(map(config.get("expression"))));
                case "actionTrigger" -> new ActionTriggerConfig(
                        string(config, "subjectCode"),
                        string(config, "actionCode"),
                        map(config.get("params")),
                        booleanValue(config.get("failOnError")),
                        booleanValue(config.get("voidReturn")),
                        com.yicore.engine.gateway.GatewayService.RouteStrategy.valueOf(string(config, "routeStrategy")),
                        string(config, "actionContractHash")
                );
                default -> throw new IllegalArgumentException("Unsupported component code");
            };
        } catch (RuntimeException failure) {
            throw new ComponentNormalizationException("canonicalConfig", failure);
        }
    }

    public Map<String, Object> expressionToPlain(ConditionExpression expression) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("logic", expression.logic().name());
        if (expression.logic() == ConditionLogic.RULE) {
            ConditionRule rule = expression.rule();
            result.put("leftPath", rule.leftPath());
            result.put("operator", rule.operator().name());
            if (rule.rightPath() != null) {
                result.put("rightPath", rule.rightPath());
            } else {
                result.put("rightLiteral", rule.rightLiteral());
            }
        } else {
            List<Object> children = new ArrayList<>(expression.children().size());
            for (ConditionExpression child : expression.children()) {
                children.add(expressionToPlain(child));
            }
            result.put("children", children);
        }
        return PlainJsonValues.immutableMapCopy(result);
    }

    public ConditionExpression expressionFromPlain(Map<String, Object> value) {
        return expressionFromPlain(value, 0);
    }

    private ConditionExpression expressionFromPlain(Map<String, Object> value, int depth) {
        if (depth >= 128) throw new IllegalArgumentException("Condition nesting exceeds limit");
        ConditionLogic logic = ConditionLogic.valueOf(string(value, "logic"));
        if (logic == ConditionLogic.RULE) {
            if (!Set.of("logic", "leftPath", "operator", "rightLiteral", "rightPath").containsAll(value.keySet())
                    || value.containsKey("rightLiteral") && value.containsKey("rightPath")) {
                throw new IllegalArgumentException("Invalid condition fields");
            }
            String rightPath = optionalString(value.get("rightPath"));
            Object rightLiteral = rightPath == null ? value.get("rightLiteral") : null;
            String leftPath = conditionPath(string(value, "leftPath"));
            if (rightPath != null) conditionPath(rightPath);
            ComparisonOperator operator = ComparisonOperator.valueOf(string(value, "operator"));
            if (operator == ComparisonOperator.MATCHES && rightLiteral instanceof String pattern && pattern.length() > 1_024)
                throw new IllegalArgumentException("Condition pattern exceeds limit");
            return ConditionExpression.rule(new ConditionRule(
                    leftPath,
                    operator,
                    rightLiteral,
                    rightPath
            ));
        }
        if (!value.keySet().equals(Set.of("logic", "children"))) throw new IllegalArgumentException("Invalid condition fields");
        Object rawChildren = value.get("children");
        if (!(rawChildren instanceof List<?> list)) {
            throw new IllegalArgumentException("children must be a list");
        }
        List<ConditionExpression> children = new ArrayList<>(list.size());
        for (Object child : list) {
            children.add(expressionFromPlain(map(child), depth + 1));
        }
        return new ConditionExpression(logic, null, children);
    }

    private static String conditionPath(String path) {
        if (!path.startsWith("$.input.") && !path.startsWith("$.vars."))
            throw new IllegalArgumentException("Condition paths must name input or vars");
        return SafeContextPath.parse(path).value();
    }

    private static String string(Map<String, Object> config, String key) {
        return string(config.get(key));
    }

    private static String string(Object value) {
        if (!(value instanceof String text)) {
            throw new IllegalArgumentException("Expected string");
        }
        return text;
    }

    private static String optionalString(Object value) {
        return value == null ? null : string(value);
    }

    private static boolean booleanValue(Object value) {
        if (!(value instanceof Boolean bool)) {
            throw new IllegalArgumentException("Expected boolean");
        }
        return bool;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        if (value == null) {
            return Map.of();
        }
        if (!(value instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("Expected map");
        }
        return (Map<String, Object>) map;
    }
}
