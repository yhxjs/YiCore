/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.contract;

import com.yicore.runtime.value.PlainJsonValues;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Version 1 of the bounded JSON Schema subset shared by authoring and invocation. */
public final class FieldSchema {
    public static final String VERSION = "1.0";
    private static final Set<String> TYPES = Set.of("object", "array", "string", "integer", "number", "boolean");
    private static final Set<String> KEYS = Set.of("type", "properties", "required", "items", "enum", "default",
            "title", "description", "format", "minimum", "maximum", "minLength", "maxLength", "minItems",
            "maxItems", "additionalProperties", "x-sensitive");
    private final Map<String, Object> definition;
    private final String type;
    private final boolean nullable;
    private final Map<String, FieldSchema> properties;
    private final Set<String> required;
    private final FieldSchema items;

    public FieldSchema(Map<String, Object> definition) { this(definition, 0, new int[]{0}); }

    private FieldSchema(Map<String, Object> source, int depth, int[] count) {
        if (source == null || depth > 16 || ++count[0] > 512) throw invalid("Schema size exceeds limit");
        this.definition = PlainJsonValues.immutableMapCopy(source);
        if (!KEYS.containsAll(definition.keySet())) throw invalid("Unsupported schema keyword");
        Object declaredType = definition.get("type");
        nullable = declaredType instanceof List<?>;
        if (nullable) {
            List<?> types = (List<?>) declaredType;
            if (types.size() != 2 || !types.contains("null")) throw invalid("Only one type plus null is supported");
            declaredType = types.get("null".equals(types.getFirst()) ? 1 : 0);
        }
        if (!(declaredType instanceof String typeName) || !TYPES.contains(typeName)) throw invalid("Invalid type");
        type = (String) declaredType;
        for (String key : List.of("title", "description", "format")) {
            if (definition.containsKey(key) && !(definition.get(key) instanceof String)) throw invalid(key);
        }
        if (definition.containsKey("x-sensitive") && !(definition.get("x-sensitive") instanceof Boolean)) throw invalid("x-sensitive");
        if (definition.containsKey("additionalProperties") && !Boolean.FALSE.equals(definition.get("additionalProperties"))) {
            throw invalid("Additional properties must be false");
        }
        Map<String, FieldSchema> fields = new LinkedHashMap<>();
        if (definition.containsKey("properties")) {
            requireType("object", "properties");
            asMap(definition.get("properties")).forEach((key, value) -> {
                if (key.isBlank() || Set.of("__proto__", "prototype", "constructor").contains(key)) throw invalid("Invalid property name");
                fields.put(key, new FieldSchema(asMap(value), depth + 1, count));
            });
        }
        properties = java.util.Collections.unmodifiableMap(fields);
        if (definition.containsKey("required")) {
            requireType("object", "required");
            if (!(definition.get("required") instanceof List<?> list)
                    || list.stream().anyMatch(item -> !(item instanceof String) || !fields.containsKey(item))
                    || list.stream().distinct().count() != list.size()) throw invalid("Invalid required fields");
            required = list.stream().map(String.class::cast).collect(java.util.stream.Collectors.toUnmodifiableSet());
        } else required = Set.of();
        if (type.equals("array")) {
            items = new FieldSchema(asMap(definition.get("items")), depth + 1, count);
        } else {
            if (definition.containsKey("items")) throw invalid("items requires array");
            items = null;
        }
        if (definition.containsKey("additionalProperties")) requireType("object", "additionalProperties");
        checkBounds("minLength", "maxLength", "string", true);
        checkBounds("minItems", "maxItems", "array", true);
        checkBounds("minimum", "maximum", "number", false);
        if (definition.containsKey("format")) {
            requireType("string", "format");
            if (!Set.of("date", "date-time", "decimal").contains(definition.get("format"))) throw invalid("Unsupported format");
        }
        if (definition.containsKey("enum")) {
            if (!(definition.get("enum") instanceof List<?> values) || values.isEmpty() || values.size() > 256) throw invalid("Invalid enum");
            for (Object option : values) {
                var errors = new ArrayList<FieldContractException.Violation>();
                normalize(option, "$", false, errors);
                if (!errors.isEmpty()) throw invalid("Enum value does not match schema");
            }
        }
        if (definition.containsKey("default")) normalizeInput(definition.get("default"));
    }

    public Map<String, Object> definition() { return definition; }
    public boolean isObject() { return type.equals("object"); }
    public Set<String> propertyNames() { return properties.keySet(); }

    /** Missing fields receive explicit defaults. Null and empty text are never coerced. */
    public Object normalizeInput(Object input) { return checked(input, false); }

    /** Undeclared fields are discarded recursively before any value crosses the component boundary. */
    public Object projectOutput(Object output) { return checked(output, true); }

    /** Display projection only: sensitive values are never returned to preview or diagnostic clients. */
    public Object redact(Object value) {
        if (Boolean.TRUE.equals(definition.get("x-sensitive"))) return "******";
        if (value instanceof Map<?, ?> map && isObject()) {
            var result = new LinkedHashMap<String, Object>();
            properties.forEach((name, field) -> { if (map.containsKey(name)) result.put(name, field.redact(map.get(name))); });
            return result;
        }
        if (value instanceof List<?> list && items != null) return list.stream().map(items::redact).toList();
        return value;
    }

    private Object checked(Object value, boolean projection) {
        var errors = new ArrayList<FieldContractException.Violation>();
        Object result = normalize(PlainJsonValues.immutableCopy(value), "$", projection, errors);
        if (!errors.isEmpty()) throw new FieldContractException(errors);
        return result;
    }

    private Object normalize(Object value, String path, boolean projection, List<FieldContractException.Violation> errors) {
        if (value == null) {
            if (!nullable) error(errors, path, "NULL");
            else checkEnum(value, path, errors);
            return null;
        }
        boolean matches = switch (type) {
            case "object" -> value instanceof Map<?, ?>;
            case "array" -> value instanceof List<?>;
            case "string" -> value instanceof String;
            case "boolean" -> value instanceof Boolean;
            case "number" -> value instanceof Number;
            case "integer" -> value instanceof Number number && decimal(number).stripTrailingZeros().scale() <= 0;
            default -> false;
        };
        if (!matches) { error(errors, path, "TYPE"); return null; }
        Object result = value;
        if (value instanceof Map<?, ?> object) {
            Map<String, Object> normalized = new LinkedHashMap<>();
            if (!projection) for (Object key : object.keySet()) {
                if (!properties.containsKey(key)) error(errors, path, "UNKNOWN_FIELD");
            }
            properties.forEach((key, field) -> {
                String childPath = path + "/" + key.replace("~", "~0").replace("/", "~1");
                if (object.containsKey(key)) normalized.put(key, field.normalize(object.get(key), childPath, projection, errors));
                else if (field.definition.containsKey("default")) normalized.put(key,
                        field.normalize(field.definition.get("default"), childPath, projection, errors));
                else if (required.contains(key)) error(errors, childPath, "REQUIRED");
            });
            result = normalized;
        } else if (value instanceof List<?> list) {
            checkRange(list.size(), "minItems", "maxItems", path, errors);
            List<Object> normalized = new ArrayList<>(list.size());
            for (int index = 0; index < list.size(); index++) normalized.add(items.normalize(list.get(index), path + "/" + index, projection, errors));
            result = normalized;
        } else if (value instanceof String string) {
            checkRange(string.codePointCount(0, string.length()), "minLength", "maxLength", path, errors);
            String format = (String) definition.get("format");
            try {
                if ("date".equals(format)) LocalDate.parse(string);
                if ("date-time".equals(format)) OffsetDateTime.parse(string);
                if ("decimal".equals(format)) new BigDecimal(string);
            } catch (DateTimeParseException | NumberFormatException failure) { error(errors, path, "FORMAT"); }
        } else if (value instanceof Number number) checkRange(number, "minimum", "maximum", path, errors);
        checkEnum(result, path, errors);
        return result;
    }

    private void checkEnum(Object value, String path, List<FieldContractException.Violation> errors) {
        if (definition.get("enum") instanceof List<?> values && values.stream().noneMatch(option -> equalJson(option, value))) {
            error(errors, path, "ENUM");
        }
    }

    private void checkRange(Number value, String lower, String upper, String path, List<FieldContractException.Violation> errors) {
        if (definition.containsKey(lower) && decimal(value).compareTo(decimal((Number) definition.get(lower))) < 0
                || definition.containsKey(upper) && decimal(value).compareTo(decimal((Number) definition.get(upper))) > 0) {
            error(errors, path, "RANGE");
        }
    }

    private void checkBounds(String lower, String upper, String expected, boolean count) {
        for (String key : List.of(lower, upper)) {
            if (!definition.containsKey(key)) continue;
            if (!type.equals(expected) && !(expected.equals("number") && type.equals("integer"))) throw invalid(key + " is invalid for type");
            if (!(definition.get(key) instanceof Number number)) throw invalid(key);
            BigDecimal value = decimal(number);
            if (count && (value.signum() < 0 || value.stripTrailingZeros().scale() > 0)) throw invalid(key);
        }
        if (definition.containsKey(lower) && definition.containsKey(upper)
                && decimal((Number) definition.get(lower)).compareTo(decimal((Number) definition.get(upper))) > 0) throw invalid("Invalid range");
    }

    private void requireType(String expected, String keyword) { if (!type.equals(expected)) throw invalid(keyword); }
    private static BigDecimal decimal(Number value) { return new BigDecimal(value.toString()); }
    private static void error(List<FieldContractException.Violation> errors, String path, String code) {
        if (errors.size() < 100) errors.add(new FieldContractException.Violation(path, code));
    }
    private static IllegalArgumentException invalid(String message) { return new IllegalArgumentException("Invalid field schema: " + message); }
    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        if (!(value instanceof Map<?, ?> map) || map.keySet().stream().anyMatch(key -> !(key instanceof String))) throw invalid("Expected schema object");
        return (Map<String, Object>) map;
    }
    /** Compares normalized plain JSON values, ignoring number representation but preserving types and array order. */
    public static boolean equalJson(Object left, Object right) {
        if (left instanceof Number a && right instanceof Number b) return decimal(a).compareTo(decimal(b)) == 0;
        if (left instanceof List<?> a && right instanceof List<?> b) {
            if (a.size() != b.size()) return false;
            for (int i = 0; i < a.size(); i++) if (!equalJson(a.get(i), b.get(i))) return false;
            return true;
        }
        if (left instanceof Map<?, ?> a && right instanceof Map<?, ?> b) {
            return a.keySet().equals(b.keySet()) && a.keySet().stream().allMatch(key -> equalJson(a.get(key), b.get(key)));
        }
        return java.util.Objects.equals(left, right);
    }
}
