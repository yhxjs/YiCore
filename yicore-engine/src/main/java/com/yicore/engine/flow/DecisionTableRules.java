/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Strict, versioned decision-table definition shared by publication and execution. */
public final class DecisionTableRules {
    public static final String MARKER = "YICORE_DECISION_TABLE_V1";
    public static final int MAX_RULES = 98;
    private static final Set<String> TOP_FIELDS = Set.of("marker", "inputColumns", "outputColumns", "defaultOutputs", "hitPolicy", "rules");

    private DecisionTableRules() { }

    public record Column(String key, String label, String type, boolean sensitive) { }
    public record Condition(String operator, Object value) { }
    public record Rule(String id, Map<String, Condition> conditions, Map<String, Object> outputs,
            String reason, String resultCode) {
        public Rule {
            conditions = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(conditions));
            outputs = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(outputs));
        }
    }
    public record Overlap(String firstRuleId, String secondRuleId) { }
    public record Definition(List<Column> inputColumns, List<Column> outputColumns,
            Map<String, Object> defaultOutputs, String hitPolicy, List<Rule> rules) {
        public Definition {
            inputColumns = List.copyOf(inputColumns);
            outputColumns = List.copyOf(outputColumns);
            defaultOutputs = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(defaultOutputs));
            rules = List.copyOf(rules);
        }
    }

    public static Definition parse(Object raw) {
        Map<String, Object> table = object(raw, "决策表结构无效");
        if (!TOP_FIELDS.containsAll(table.keySet()) || !MARKER.equals(table.get("marker")))
            throw invalid("决策表协议版本或字段无效");
        String hitPolicy = text(table.getOrDefault("hitPolicy", "FIRST_MATCH"), "决策表命中策略无效");
        if (!Set.of("FIRST_MATCH", "UNIQUE", "ALL_COLLECT").contains(hitPolicy)) throw invalid("决策表命中策略无效");
        List<Column> inputs = columns(table.get("inputColumns"));
        List<Column> outputs = columns(table.get("outputColumns"));
        if (inputs.size() > 16 || outputs.isEmpty() || outputs.size() > 16) throw invalid("决策表输入或输出字段数量无效");
        var inputKeys = keys(inputs);
        var outputKeys = keys(outputs);
        Map<String, Object> defaults = values(table.get("defaultOutputs"), "默认结果结构无效");
        requireOutputs(defaults, outputs, "默认结果必须包含类型正确的全部输出字段");
        List<?> rawRules = array(table.get("rules"), "决策表规则结构无效");
        if (rawRules.size() > MAX_RULES) throw invalid("决策表最多支持 " + MAX_RULES + " 条规则");
        if (!inputs.isEmpty() && rawRules.isEmpty()) throw invalid("至少添加一条规则");
        if (inputs.isEmpty() && !rawRules.isEmpty()) throw invalid("没有输入字段时请配置默认结果");
        var rules = new ArrayList<Rule>(rawRules.size());
        var ids = new LinkedHashSet<String>();
        for (int index = 0; index < rawRules.size(); index++) {
            Map<String, Object> row = object(rawRules.get(index), "决策表规则结构无效");
            if (!Set.of("ruleId", "conditions", "outputs", "reason", "resultCode").containsAll(row.keySet()))
                throw invalid("决策表规则包含不支持的字段");
            String id = text(row.get("ruleId"), "规则编号无效");
            if (!id.matches("[A-Za-z0-9_-]{1,64}") || !ids.add(id)) throw invalid("规则编号无效或重复");
            Map<String, Object> rawConditions = values(row.get("conditions"), "规则条件结构无效");
            if (!inputKeys.containsAll(rawConditions.keySet())) throw invalid("规则包含未定义的输入字段");
            var conditions = new LinkedHashMap<String, Condition>();
            boolean hasCondition = false;
            for (var entry : rawConditions.entrySet()) {
                if (entry.getValue() == null) { conditions.put(entry.getKey(), null); continue; }
                Map<String, Object> cell = object(entry.getValue(), "规则条件结构无效");
                if (!cell.keySet().equals(Set.of("operator", "value"))) throw invalid("规则条件结构无效");
                String operator = text(cell.get("operator"), "规则条件比较符无效");
                if (!Set.of("EQ", "NE", "GT", "GE", "LT", "LE").contains(operator)) throw invalid("规则条件比较符无效");
                Column column = inputs.stream().filter(value -> value.key().equals(entry.getKey())).findFirst().orElseThrow();
                Object value = cell.get("value");
                if (!matchesType(value, column.type()) || numericOperator(operator) && !numeric(column.type()))
                    throw invalid("规则条件的比较符或比较值与输入字段类型不匹配");
                conditions.put(entry.getKey(), new Condition(operator, value));
                hasCondition = true;
            }
            if (!hasCondition) throw invalid("每条规则至少需要一个条件");
            Map<String, Object> ruleOutputs = values(row.get("outputs"), "规则输出结构无效");
            requireOutputs(ruleOutputs, outputs, "每条规则都必须配置类型正确的全部输出字段");
            String reason = optionalText(row.get("reason"), 256, "命中原因不能超过 256 个字符");
            String resultCode = optionalText(row.get("resultCode"), 64, "结果码不能超过 64 个字符");
            rules.add(new Rule(id, conditions, ruleOutputs, reason, resultCode));
        }
        var definition = new Definition(inputs, outputs, defaults, hitPolicy, rules);
        if ("UNIQUE".equals(hitPolicy) && !overlaps(definition).isEmpty())
            throw invalid("唯一命中策略不允许规则条件重叠");
        return definition;
    }

    public static List<Overlap> overlaps(Definition definition) {
        var result = new ArrayList<Overlap>();
        for (int first = 0; first < definition.rules().size(); first++) {
            for (int second = first + 1; second < definition.rules().size(); second++) {
                Rule left = definition.rules().get(first), right = definition.rules().get(second);
                boolean overlap = definition.inputColumns().stream().allMatch(column -> constraintsOverlap(
                        column.type(), left.conditions().get(column.key()), right.conditions().get(column.key())));
                if (overlap) result.add(new Overlap(left.id(), right.id()));
            }
        }
        return List.copyOf(result);
    }

    public static boolean matches(Rule rule, Map<String, Object> input, List<Column> columns) {
        for (Column column : columns) {
            Condition condition = rule.conditions().get(column.key());
            if (condition != null && !matches(condition, input.get(column.key()), column.type())) return false;
        }
        return true;
    }

    public static Map<String, Object> inputSchema(Definition definition) { return schema(definition.inputColumns()); }

    public static Map<String, Object> outputSchema(Definition definition) {
        var row = schema(definition.outputColumns());
        if ("ALL_COLLECT".equals(definition.hitPolicy()))
            return Map.of("type", "array", "items", row, "maxItems", MAX_RULES);
        return row;
    }

    public static Map<String, Object> componentOutputSchema(Definition definition) {
        return Map.of("type", "object", "properties", Map.of("result", outputSchema(definition)),
                "required", List.of("result"), "additionalProperties", false);
    }

    private static boolean constraintsOverlap(String type, Condition first, Condition second) {
        if (first == null || second == null) return true;
        if ("boolean".equals(type)) {
            return matches(first, false, type) && matches(second, false, type)
                    || matches(first, true, type) && matches(second, true, type);
        }
        if (!numeric(type)) {
            if ("EQ".equals(first.operator())) return matches(second, first.value(), type);
            if ("EQ".equals(second.operator())) return matches(first, second.value(), type);
            return true;
        }
        Bound lower = null, upper = null;
        var excluded = new ArrayList<BigDecimal>();
        for (Condition condition : List.of(first, second)) {
            BigDecimal value = decimal(condition.value());
            switch (condition.operator()) {
                case "EQ" -> { lower = strongerLower(lower, new Bound(value, true)); upper = strongerUpper(upper, new Bound(value, true)); }
                case "NE" -> excluded.add(value);
                case "GT" -> lower = strongerLower(lower, new Bound(value, false));
                case "GE" -> lower = strongerLower(lower, new Bound(value, true));
                case "LT" -> upper = strongerUpper(upper, new Bound(value, false));
                case "LE" -> upper = strongerUpper(upper, new Bound(value, true));
                default -> throw invalid("规则条件比较符无效");
            }
        }
        if (lower == null || upper == null) return true;
        int compared = lower.value().compareTo(upper.value());
        if (compared < 0) return true;
        if (compared > 0 || !lower.inclusive() || !upper.inclusive()) return false;
        BigDecimal boundary = lower.value();
        return excluded.stream().noneMatch(value -> value.compareTo(boundary) == 0);
    }

    private static boolean matches(Condition condition, Object actual, String type) {
        int comparison;
        if (actual == null) return false;
        if (numeric(type)) comparison = decimal(actual).compareTo(decimal(condition.value()));
        else comparison = actual.equals(condition.value()) ? 0 : 1;
        return switch (condition.operator()) {
            case "EQ" -> comparison == 0;
            case "NE" -> comparison != 0;
            case "GT" -> comparison > 0;
            case "GE" -> comparison >= 0;
            case "LT" -> comparison < 0;
            case "LE" -> comparison <= 0;
            default -> false;
        };
    }

    private static Bound strongerLower(Bound previous, Bound next) {
        if (previous == null) return next;
        int comparison = previous.value().compareTo(next.value());
        return comparison > 0 || comparison == 0 && !previous.inclusive() ? previous : next;
    }
    private static Bound strongerUpper(Bound previous, Bound next) {
        if (previous == null) return next;
        int comparison = previous.value().compareTo(next.value());
        return comparison < 0 || comparison == 0 && !previous.inclusive() ? previous : next;
    }
    private record Bound(BigDecimal value, boolean inclusive) { }

    private static void requireOutputs(Map<String, Object> values, List<Column> columns, String message) {
        if (values.size() != columns.size()) throw invalid(message);
        for (Column column : columns) if (!values.containsKey(column.key()) || !matchesType(values.get(column.key()), column.type())) throw invalid(message);
    }
    private static List<Column> columns(Object raw) {
        List<?> values = array(raw, "决策表字段结构无效");
        var result = new ArrayList<Column>(values.size());
        var keys = new LinkedHashSet<String>();
        for (Object item : values) {
            Map<String, Object> value = object(item, "决策表字段结构无效");
            if (!Set.of("key", "label", "type", "sensitive").containsAll(value.keySet())
                    || !value.keySet().containsAll(Set.of("key", "label", "type"))) throw invalid("决策表字段结构无效");
            String key = text(value.get("key"), "决策表字段编码无效"), type = text(value.get("type"), "决策表字段类型无效");
            String label = value.get("label") == null ? "" : text(value.get("label"), "决策表字段名称无效");
            if (!key.matches("[A-Za-z][A-Za-z0-9_]{0,63}") || Set.of("__proto__", "prototype", "constructor").contains(key)
                    || !keys.add(key) || !Set.of("string", "integer", "number", "boolean").contains(type) || label.length() > 128)
                throw invalid("决策表字段编码重复、字段类型无效或字段名称过长");
            Object rawSensitive = value.getOrDefault("sensitive", false);
            if (!(rawSensitive instanceof Boolean sensitive)) throw invalid("敏感字段标识无效");
            result.add(new Column(key, label, type, sensitive));
        }
        return List.copyOf(result);
    }
    private static Set<String> keys(List<Column> columns) {
        var result = new LinkedHashSet<String>(); columns.forEach(column -> result.add(column.key())); return result;
    }
    private static Map<String, Object> schema(List<Column> columns) {
        var properties = new LinkedHashMap<String, Object>();
        for (Column column : columns) {
            var field = new LinkedHashMap<String, Object>();
            field.put("type", column.type()); field.put("title", column.label());
            if (column.sensitive()) field.put("x-sensitive", true);
            properties.put(column.key(), field);
        }
        return Map.of("type", "object", "properties", properties,
                "required", columns.stream().map(Column::key).toList(), "additionalProperties", false);
    }
    private static Map<String, Object> values(Object raw, String message) {
        Map<String, Object> source = object(raw, message);
        var result = new LinkedHashMap<String, Object>();
        source.forEach((key, value) -> result.put(key, copyJson(value)));
        return result;
    }
    private static Object copyJson(Object value) {
        if (value instanceof Map<?, ?> map) return values(map, "决策表值结构无效");
        if (value instanceof List<?> list) return list.stream().map(DecisionTableRules::copyJson).toList();
        return value;
    }
    private static Map<String, Object> object(Object raw, String message) {
        if (!(raw instanceof Map<?, ?> map)) throw invalid(message);
        var result = new LinkedHashMap<String, Object>();
        map.forEach((key, value) -> {
            if (!(key instanceof String text)) throw invalid(message);
            result.put(text, value);
        });
        return result;
    }
    private static List<?> array(Object raw, String message) { if (!(raw instanceof List<?> list)) throw invalid(message); return list; }
    private static String text(Object raw, String message) { if (!(raw instanceof String value) || value.isBlank()) throw invalid(message); return value; }
    private static String optionalText(Object raw, int limit, String message) {
        if (raw == null) return "";
        if (!(raw instanceof String value) || value.length() > limit) throw invalid(message);
        return value;
    }
    private static boolean matchesType(Object value, String type) {
        return switch (type) {
            case "string" -> value instanceof String;
            case "integer" -> value instanceof Number number && decimal(number).stripTrailingZeros().scale() <= 0;
            case "number" -> value instanceof Number;
            case "boolean" -> value instanceof Boolean;
            default -> false;
        };
    }
    private static boolean numeric(String type) { return "integer".equals(type) || "number".equals(type); }
    private static boolean numericOperator(String operator) { return Set.of("GT", "GE", "LT", "LE").contains(operator); }
    private static BigDecimal decimal(Object value) { try { return new BigDecimal(value.toString()); } catch (RuntimeException invalid) { throw invalid("规则数值无效"); } }
    private static IllegalArgumentException invalid(String message) { return new IllegalArgumentException(message); }
}
