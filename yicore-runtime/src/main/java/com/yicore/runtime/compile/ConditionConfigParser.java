/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.compile;

import com.google.re2j.Pattern;
import com.google.re2j.PatternSyntaxException;
import com.yicore.runtime.condition.ComparisonOperator;
import com.yicore.runtime.condition.ConditionExpression;
import com.yicore.runtime.condition.ConditionLogic;
import com.yicore.runtime.condition.ConditionRule;
import com.yicore.runtime.condition.SelectorKind;
import com.yicore.runtime.condition.SwitchSelector;
import com.yicore.runtime.context.SafeContextPath;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

final class ConditionConfigParser {
    static final String EXPRESSION_KEY = "conditionExpression";
    static final String SELECTOR_KEY = "selector";
    private static final int MAX_DEPTH = 128;
    private static final int MAX_REGEX_LENGTH = 1_024;

    private ConditionConfigParser() {
    }

    static ConditionExpression expression(Object value) {
        return expression(value, 0);
    }

    static SwitchSelector selector(Object value) {
        Map<String, Object> map = stringMap(value);
        requireKeys(map, Set.of("kind", "value"));
        SelectorKind kind = enumValue(map.get("kind"), SelectorKind.class);
        if (!(map.get("value") instanceof String text)) {
            throw invalid();
        }
        SwitchSelector selector = new SwitchSelector(kind, text);
        if (selector.kind() == SelectorKind.PATH) {
            validatePath(selector.value());
        }
        return selector;
    }

    private static ConditionExpression expression(Object value, int depth) {
        if (depth >= MAX_DEPTH) {
            throw invalid();
        }
        Map<String, Object> map = stringMap(value);
        ConditionLogic logic = enumValue(map.get("logic"), ConditionLogic.class);
        return switch (logic) {
            case RULE -> {
                requireKeys(map, Set.of("logic", "rule"));
                yield ConditionExpression.rule(rule(map.get("rule")));
            }
            case AND, OR, NOT -> {
                requireKeys(map, Set.of("logic", "children"));
                if (!(map.get("children") instanceof List<?> rawChildren)) {
                    throw invalid();
                }
                List<ConditionExpression> children = new ArrayList<>(rawChildren.size());
                for (Object child : rawChildren) {
                    children.add(expression(child, depth + 1));
                }
                yield new ConditionExpression(logic, null, children);
            }
        };
    }

    private static ConditionRule rule(Object value) {
        Map<String, Object> map = stringMap(value);
        Set<String> allowed = Set.of("leftPath", "operator", "rightLiteral", "rightPath");
        requireAllowedKeys(map, allowed);
        if (!(map.get("leftPath") instanceof String leftPath)) {
            throw invalid();
        }
        ComparisonOperator operator = enumValue(map.get("operator"), ComparisonOperator.class);
        boolean unary = operator == ComparisonOperator.IS_NULL
                || operator == ComparisonOperator.NOT_NULL
                || operator == ComparisonOperator.EMPTY
                || operator == ComparisonOperator.NOT_EMPTY;
        boolean hasLiteral = map.containsKey("rightLiteral");
        boolean hasPath = map.containsKey("rightPath");
        boolean permitsNullLiteral = operator == ComparisonOperator.EQ || operator == ComparisonOperator.NE;
        if (unary ? hasLiteral || hasPath : hasLiteral == hasPath || hasLiteral && map.get("rightLiteral") == null
                && !permitsNullLiteral) {
            throw invalid();
        }
        String rightPath = null;
        if (hasPath) {
            if (!(map.get("rightPath") instanceof String path)) {
                throw invalid();
            }
            rightPath = path;
        }
        ConditionRule rule = new ConditionRule(leftPath, operator, map.get("rightLiteral"), rightPath);
        validatePath(rule.leftPath());
        if (rule.rightPath() != null) {
            validatePath(rule.rightPath());
        }
        if (operator == ComparisonOperator.MATCHES && rule.rightPath() == null) {
            if (!(rule.rightLiteral() instanceof String regex)) {
                throw invalid();
            }
            validateRegex(regex);
        }
        return rule;
    }

    private static void validatePath(String path) {
        try {
            SafeContextPath.parse(path);
        } catch (IllegalArgumentException failure) {
            throw invalid();
        }
    }

    private static void validateRegex(String regex) {
        if (regex.length() > MAX_REGEX_LENGTH) {
            throw invalid();
        }
        try {
            Pattern.compile(regex);
        } catch (PatternSyntaxException failure) {
            throw invalid();
        }
    }

    private static Map<String, Object> stringMap(Object value) {
        if (!(value instanceof Map<?, ?> raw)) {
            throw invalid();
        }
        Map<String, Object> result = new java.util.LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : raw.entrySet()) {
            if (!(entry.getKey() instanceof String key)) {
                throw invalid();
            }
            result.put(key, entry.getValue());
        }
        return result;
    }

    private static void requireKeys(Map<String, Object> map, Set<String> expected) {
        if (!map.keySet().equals(expected)) {
            throw invalid();
        }
    }

    private static void requireAllowedKeys(Map<String, Object> map, Set<String> allowed) {
        if (!allowed.containsAll(map.keySet()) || !map.containsKey("leftPath") || !map.containsKey("operator")) {
            throw invalid();
        }
    }

    private static <T extends Enum<T>> T enumValue(Object value, Class<T> type) {
        if (!(value instanceof String text) || text.isBlank()) {
            throw invalid();
        }
        try {
            return Enum.valueOf(type, text.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException failure) {
            throw invalid();
        }
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid condition configuration");
    }
}
