/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.normalize;

import com.yicore.engine.action.ActionMethodMeta;
import com.yicore.engine.action.ActionParamMeta;
import com.yicore.engine.action.ActionRegistry;
import com.yicore.runtime.condition.ConditionExpression;
import com.yicore.runtime.ir.ResiliencePolicy;
import com.yicore.runtime.value.PlainJsonValues;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

@Component
public final class ComponentNodeNormalizer {
    private static final long MAX_TIMEOUT_MS = 300_000;
    private static final int MAX_RETRIES = 10;
    private static final long MAX_RETRY_INTERVAL_MS = 60_000;
    private static final Pattern VARIABLE_ID = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,63}");
    private static final Set<String> RESILIENCE_FIELDS = Set.of(
            "timeoutMs", "maxRetries", "retryIntervalMs"
    );
    private static final Set<String> VAR_FIELDS = fields("targetVar", "value");
    private static final Set<String> CONDITION_FIELDS = fields("expression");
    private static final Set<String> ACTION_FIELDS = fields(
            "subjectCode", "actionCode", "params", "outputVar", "failOnError",
            "subjectName", "actionName", "routeStrategy"
    );

    private final ActionRegistry actionRegistry;
    private final NormalizedComponentConfigCodec codec = new NormalizedComponentConfigCodec();

    public ComponentNodeNormalizer(ActionRegistry actionRegistry) {
        this.actionRegistry = java.util.Objects.requireNonNull(actionRegistry, "actionRegistry");
    }

    public NormalizedComponentNode normalize(
            String nodeId,
            String componentCode,
            Map<String, Object> rawConfig
    ) {
        requireText(nodeId, "nodeId");
        try {
            Map<String, Object> raw = PlainJsonValues.mutableMapCopy(rawConfig);
            Set<String> allowed = allowedFields(componentCode);
            rejectUnknown(raw, allowed);
            ResiliencePolicy resilience = resilience(raw, componentCode);
            return switch (componentCode) {
                case "varAssign" -> variable(nodeId, raw, resilience);
                case "conditionJudge" -> condition(nodeId, raw, resilience);
                case "actionTrigger" -> action(nodeId, raw, resilience);
                default -> throw invalid("componentCode");
            };
        } catch (ComponentNormalizationException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new ComponentNormalizationException("config", failure);
        }
    }

    private NormalizedComponentNode variable(
            String nodeId,
            Map<String, Object> raw,
            ResiliencePolicy resilience
    ) {
        String targetVar = variableId(raw.get("targetVar"), true, "targetVar");
        Object value = raw.get("value");
        VarAssignConfig typed = new VarAssignConfig(value);
        Map<String, Object> canonical = new LinkedHashMap<>();
        canonical.put("targetVar", targetVar);
        if (value != null) {
            canonical.put("value", value);
        }
        addResilience(canonical, raw, resilience);
        return normalized(nodeId, "varAssign", typed, canonical, resilience, output(targetVar), false);
    }

    private NormalizedComponentNode condition(
            String nodeId,
            Map<String, Object> raw,
            ResiliencePolicy resilience
    ) {
        ConditionExpression expression = codec.expressionFromPlain(object(raw.get("expression"), "expression"));
        ConditionJudgeConfig typed = new ConditionJudgeConfig(expression);
        Map<String, Object> canonical = new LinkedHashMap<>();
        canonical.put("expression", codec.expressionToPlain(expression));
        addResilience(canonical, raw, resilience);
        return normalized(nodeId, "conditionJudge", typed, canonical, resilience, Map.of(), false);
    }

    private NormalizedComponentNode action(
            String nodeId,
            Map<String, Object> raw,
            ResiliencePolicy resilience
    ) {
        String subjectCode = requiredText(raw.get("subjectCode"), "subjectCode");
        String actionCode = requiredText(raw.get("actionCode"), "actionCode");
        Map<String, Object> params = object(raw.get("params"), "params");
        boolean failOnError = optionalBoolean(raw.get("failOnError"), true, "failOnError");
        String outputVar = variableId(raw.get("outputVar"), false, "outputVar");
        ActionMethodMeta action = actionRegistry.getAction(subjectCode, actionCode);
        validateAction(action);
        boolean voidReturn = action.isVoidReturn();
        String actionContractHash = action.contractHash();
        com.yicore.engine.gateway.GatewayService.RouteStrategy routeStrategy;
        try { routeStrategy = com.yicore.engine.gateway.GatewayService.RouteStrategy.valueOf(String.valueOf(raw.getOrDefault("routeStrategy", "ROUND_ROBIN"))); }
        catch (IllegalArgumentException e) { throw invalid("routeStrategy"); }
        ActionTriggerConfig typed = new ActionTriggerConfig(
                subjectCode, actionCode, params, failOnError, voidReturn, routeStrategy, actionContractHash);

        Map<String, Object> canonical = new LinkedHashMap<>();
        canonical.put("subjectCode", subjectCode);
        canonical.put("actionCode", actionCode);
        canonical.put("routeStrategy", routeStrategy.name());
        if (!params.isEmpty()) {
            canonical.put("params", params);
        }
        canonical.put("failOnError", failOnError);
        canonical.put("voidReturn", voidReturn);
        canonical.put("actionContractHash", actionContractHash);
        copyOptionalDisplay(raw, canonical, "subjectName");
        copyOptionalDisplay(raw, canonical, "actionName");
        if (outputVar != null) {
            canonical.put("outputVar", outputVar);
        }
        addResilience(canonical, raw, resilience);
        Map<String, String> output = voidReturn ? Map.of() : output(outputVar);
        return normalized(nodeId, "actionTrigger", typed, canonical, resilience, output, !failOnError);
    }

    private static void validateAction(ActionMethodMeta action) {
        if (action == null || action.getParams() == null) {
            throw invalid("actionCode");
        }
        Set<String> names = new LinkedHashSet<>();
        List<ActionParamMeta> params = action.getParams();
        for (int index = 0; index < params.size(); index++) {
            ActionParamMeta param = params.get(index);
            if (param == null || param.getName() == null || param.getName().isBlank()
                    || !names.add(param.getName())) {
                throw invalid("params");
            }
            String type = param.getType();
            if (type == null || !Set.of("string", "number", "boolean", "json").contains(type)) {
                throw invalid("params." + param.getName());
            }
        }
    }

    private static ResiliencePolicy resilience(Map<String, Object> raw, String componentCode) {
        long timeoutMs = integerOrDefault(raw.get("timeoutMs"), "timeoutMs", MAX_TIMEOUT_MS, 0);
        long retries = integerOrDefault(raw.get("maxRetries"), "maxRetries", MAX_RETRIES, 0);
        long interval = integerOrDefault(
                raw.get("retryIntervalMs"), "retryIntervalMs", MAX_RETRY_INTERVAL_MS, 0);
        if (("conditionJudge".equals(componentCode) || "actionTrigger".equals(componentCode)) && retries != 0) {
            throw invalid("maxRetries");
        }
        if (("conditionJudge".equals(componentCode) || "actionTrigger".equals(componentCode)) && interval != 0) {
            throw invalid("retryIntervalMs");
        }
        return new ResiliencePolicy(timeoutMs, Math.toIntExact(retries), interval);
    }

    private static long integerOrDefault(Object value, String field, long maximum, long fallback) {
        return value == null ? fallback : integer(value, field, maximum);
    }

    private static long integer(Object value, String field, long maximum) {
        if (!(value instanceof Number number) || value instanceof Float || value instanceof Double) {
            throw invalid(field);
        }
        try {
            BigInteger integer = new BigDecimal(number.toString()).toBigIntegerExact();
            long result = integer.longValueExact();
            if (result < 0 || result > maximum) {
                throw invalid(field);
            }
            return result;
        } catch (ArithmeticException | NumberFormatException failure) {
            throw new ComponentNormalizationException(field, failure);
        }
    }

    private static Map<String, Object> object(Object value, String field) {
        if (value == null) {
            return Map.of();
        }
        if (!(value instanceof Map<?, ?> map)) {
            throw invalid(field);
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> typed = (Map<String, Object>) map;
        return PlainJsonValues.immutableMapCopy(typed);
    }

    private static String variableId(Object value, boolean required, String field) {
        if (value == null) {
            if (required) {
                throw invalid(field);
            }
            return null;
        }
        if (!(value instanceof String text)) {
            throw invalid(field);
        }
        String trimmed = text.trim();
        if (trimmed.isEmpty() && !required) {
            return null;
        }
        if (!VARIABLE_ID.matcher(trimmed).matches()) {
            throw invalid(field);
        }
        return trimmed;
    }

    private static boolean optionalBoolean(Object value, boolean fallback, String field) {
        if (value == null) {
            return fallback;
        }
        if (!(value instanceof Boolean bool)) {
            throw invalid(field);
        }
        return bool;
    }

    private static String requiredText(Object value, String field) {
        if (!(value instanceof String text) || text.trim().isEmpty()) {
            throw invalid(field);
        }
        return text.trim();
    }

    private static void copyOptionalDisplay(
            Map<String, Object> raw,
            Map<String, Object> canonical,
            String field
    ) {
        if (!raw.containsKey(field)) {
            return;
        }
        Object value = raw.get(field);
        if (!(value instanceof String)) {
            throw invalid(field);
        }
        canonical.put(field, value);
    }

    private static void addResilience(
            Map<String, Object> canonical,
            Map<String, Object> raw,
            ResiliencePolicy resilience
    ) {
        if (raw.containsKey("timeoutMs")) {
            canonical.put("timeoutMs", resilience.timeoutMs());
        }
        if (raw.containsKey("maxRetries")) {
            canonical.put("maxRetries", resilience.maxRetries());
        }
        if (raw.containsKey("retryIntervalMs")) {
            canonical.put("retryIntervalMs", resilience.retryIntervalMs());
        }
    }

    private static NormalizedComponentNode normalized(
            String nodeId,
            String componentCode,
            ComponentConfig typed,
            Map<String, Object> canonical,
            ResiliencePolicy resilience,
            Map<String, String> outputMap,
            boolean skip
    ) {
        return new NormalizedComponentNode(
                nodeId, componentCode, typed, canonicalMap(canonical), resilience, outputMap, skip);
    }

    private static Map<String, String> output(String variable) {
        return variable == null ? Map.of() : Map.of("value", "vars." + variable);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> canonicalMap(Map<String, Object> source) {
        return (Map<String, Object>) canonicalValue(source);
    }

    private static Object canonicalValue(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> sorted = new TreeMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                sorted.put((String) entry.getKey(), canonicalValue(entry.getValue()));
            }
            return new LinkedHashMap<>(sorted);
        }
        if (value instanceof List<?> list) {
            List<Object> copy = new ArrayList<>(list.size());
            for (Object item : list) {
                copy.add(canonicalValue(item));
            }
            return copy;
        }
        return value;
    }

    private static void rejectUnknown(Map<String, Object> raw, Set<String> allowed) {
        TreeSet<String> unknown = new TreeSet<>(raw.keySet());
        unknown.removeAll(allowed);
        if (!unknown.isEmpty()) {
            throw invalid(unknown.first());
        }
    }

    private static Set<String> allowedFields(String componentCode) {
        return switch (componentCode) {
            case "varAssign" -> VAR_FIELDS;
            case "conditionJudge" -> CONDITION_FIELDS;
            case "actionTrigger" -> ACTION_FIELDS;
            default -> throw invalid("componentCode");
        };
    }

    private static Set<String> fields(String... componentFields) {
        Set<String> fields = new LinkedHashSet<>(RESILIENCE_FIELDS);
        fields.addAll(List.of(componentFields));
        return Set.copyOf(fields);
    }

    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw invalid(field);
        }
    }

    private static ComponentNormalizationException invalid(String field) {
        return new ComponentNormalizationException(field);
    }
}
