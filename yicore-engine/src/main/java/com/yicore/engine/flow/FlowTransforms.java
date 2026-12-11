/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.re2j.Pattern;
import com.yicore.runtime.contract.FieldSchema;
import com.yicore.runtime.value.PlainJsonValues;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.*;

/** Versioned, bounded field operations. Text never becomes an expression or a template. */
public final class FlowTransforms {
    private static final Set<String> FUNCTIONS = Set.of("TRIM", "UPPER", "LOWER", "EMPTY_TO_NULL", "NULL_DEFAULT", "TO_STRING", "TO_NUMBER", "TO_INTEGER", "TO_BOOLEAN", "DECIMAL_TEXT", "DATE_ISO", "DATETIME_UTC", "ROUND", "MATCHES", "JSON_GET", "ADD", "SUBTRACT", "MULTIPLY", "DIVIDE", "MODULO");
    private static final Set<String> ARITHMETIC = Set.of("ADD", "SUBTRACT", "MULTIPLY", "DIVIDE", "MODULO");
    private static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder().streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(32).maxNumberLength(128).maxStringLength(65536).build()).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    private static final Set<String> DATES = Set.of("yyyy-MM-dd", "yyyy/MM/dd", "yyyyMMdd", "dd/MM/yyyy", "MM/dd/yyyy");
    private FlowTransforms() { }
    static boolean arithmetic(String function) { return ARITHMETIC.contains(function); }
    public static Map<String, Object> outputSchema(Map<String, Object> input, List<Map<String, Object>> steps) {
        if (steps == null || steps.isEmpty()) return input;
        if (steps.size() > 16) throw invalid("每个字段最多 16 个处理步骤");
        Map<String, Object> current = input;
        for (var step : steps) {
            String function = validate(step); String type = type(current); boolean nullable = current.get("type") instanceof List<?>;
            if (function.equals("JSON_GET")) {
                if (!Set.of("string", "object", "array").contains(type)) throw invalid("JSON 取值需要 JSON 文本、对象或列表来源");
                var schema = new LinkedHashMap<>(object(step.get("schema")));
                if (nullable) schema.put("type", List.of(type(schema), "null"));
                if (jsonSensitive(current, JsonPointer.compile((String) step.get("path")))) schema.put("x-sensitive", true);
                current = schema; continue;
            }
            if (arithmetic(function) && !Set.of("number", "integer").contains(type)) throw invalid("数值运算需要数值来源，请先转数值");
            if (Set.of("TRIM", "UPPER", "LOWER", "EMPTY_TO_NULL", "DATE_ISO", "DATETIME_UTC", "MATCHES").contains(function) && !type.equals("string")) throw invalid("该处理需要文本来源");
            if (Set.of("TO_NUMBER", "TO_INTEGER", "DECIMAL_TEXT").contains(function) && !Set.of("string", "number", "integer").contains(type)) throw invalid("数值转换需要文本或数值来源");
            if (function.equals("ROUND") && !Set.of("number", "integer").contains(type)) throw invalid("四舍五入需要数值来源");
            if (function.equals("TO_BOOLEAN") && !Set.of("string", "boolean").contains(type)) throw invalid("布尔转换需要文本或布尔来源");
            if (function.equals("TO_STRING") && !Set.of("string", "number", "integer", "boolean").contains(type)) throw invalid("文本转换需要标量来源");
            if (function.equals("NULL_DEFAULT")) {
                var nonNull = new LinkedHashMap<>(current); nonNull.put("type", type);
                new FieldSchema(nonNull).normalizeInput(step.get("value")); current = nonNull; continue;
            }
            String next = switch (function) {
                case "TO_STRING", "DECIMAL_TEXT", "DATE_ISO", "DATETIME_UTC" -> "string";
                case "TO_NUMBER", "ROUND", "ADD", "SUBTRACT", "MULTIPLY", "DIVIDE", "MODULO" -> "number";
                case "TO_INTEGER" -> "integer";
                case "TO_BOOLEAN" -> "boolean";
                default -> type;
            };
            var schema = new LinkedHashMap<String, Object>(); schema.put("type", nullable || function.equals("EMPTY_TO_NULL") ? List.of(next, "null") : next);
            if (Boolean.TRUE.equals(current.get("x-sensitive"))) schema.put("x-sensitive", true);
            if (function.equals("DATE_ISO")) schema.put("format", "date");
            if (function.equals("DATETIME_UTC")) schema.put("format", "date-time");
            if (function.equals("DECIMAL_TEXT")) schema.put("format", "decimal");
            current = schema;
        }
        return current;
    }
    public static Object apply(Object value, List<Map<String, Object>> steps) {
        return apply(value, steps, operand -> {
            if (!"CONSTANT".equals(operand.get("kind"))) throw invalid("运算参数需要运行时字段");
            return operand.get("value");
        });
    }
    static Object apply(Object value, List<Map<String, Object>> steps, java.util.function.Function<Map<String, Object>, Object> resolveOperand) {
        if (steps == null) return value;
        if (steps.size() > 16) throw invalid("处理步骤过多");
        for (var step : steps) {
            String function = validate(step);
            if (function.equals("NULL_DEFAULT")) { if (value == null) value = PlainJsonValues.mutableCopy(step.get("value")); continue; }
            if (value == null) continue;
            if (value instanceof String text && text.length() > 65536) throw invalid("处理文本超过长度限制");
            try {
                value = switch (function) {
                    case "TRIM" -> text(value).strip();
                    case "UPPER" -> text(value).toUpperCase(Locale.ROOT);
                    case "LOWER" -> text(value).toLowerCase(Locale.ROOT);
                    case "EMPTY_TO_NULL" -> text(value).isEmpty() ? null : value;
                    case "TO_STRING" -> scalarText(value);
                    case "TO_NUMBER" -> safeNumber(decimal(value));
                    case "TO_INTEGER" -> safeNumber(decimal(value).setScale(0, RoundingMode.UNNECESSARY));
                    case "TO_BOOLEAN" -> bool(value);
                    case "DECIMAL_TEXT" -> decimal(value).stripTrailingZeros().toPlainString();
                    case "DATE_ISO" -> LocalDate.parse(text(value), DateTimeFormatter.ofPattern(String.valueOf(step.get("format")).replace("yyyy", "uuuu"), Locale.ROOT).withResolverStyle(ResolverStyle.STRICT)).toString();
                    case "DATETIME_UTC" -> OffsetDateTime.parse(text(value)).toInstant().toString();
                    case "ROUND" -> safeNumber(decimal(value).setScale(((Number) step.get("digits")).intValue(), RoundingMode.HALF_UP));
                    case "JSON_GET" -> jsonValue(value, step);
                    case "ADD", "SUBTRACT", "MULTIPLY", "DIVIDE", "MODULO" -> calculate(function, value, resolveOperand.apply(object(step.get("operand"))));
                    case "MATCHES" -> { if (!Pattern.compile(String.valueOf(step.get("pattern"))).matcher(text(value)).matches()) throw invalid("文本格式不匹配"); yield value; }
                    default -> throw invalid("处理函数不可用");
                };
            } catch (ArithmeticException | java.time.DateTimeException failure) { throw invalid("字段值无法按配置转换"); }
        }
        return value;
    }
    private static String validate(Map<String, Object> step) {
        if (step == null || !Integer.valueOf(1).equals(step.get("version")) && !(step.get("version") instanceof Number n && n.doubleValue() == 1)) throw invalid("不支持的处理函数版本");
        String function = String.valueOf(step.get("function"));
        if (!FUNCTIONS.contains(function)) throw invalid("处理函数不可用");
        var allowed = new HashSet<>(Set.of("function", "version"));
        String parameter = switch (function) { case "NULL_DEFAULT" -> "value"; case "DATE_ISO" -> "format"; case "ROUND" -> "digits"; case "MATCHES" -> "pattern"; case "ADD", "SUBTRACT", "MULTIPLY", "DIVIDE", "MODULO" -> "operand"; default -> null; };
        if (parameter != null) allowed.add(parameter);
        if (function.equals("JSON_GET")) allowed.addAll(Set.of("path", "schema"));
        if (!allowed.containsAll(step.keySet())) throw invalid("处理参数不支持");
        if (function.equals("JSON_GET")) {
            if (!(step.get("path") instanceof String path) || path.length() > 2048 || path.chars().filter(c -> c == '/').count() > 16) throw invalid("JSON 路径最多 16 层、2048 个字符");
            JsonPointer.compile(path);
            new FieldSchema(object(step.get("schema")));
        }
        if (arithmetic(function)) {
            var operand = object(step.get("operand"));
            if ("CONSTANT".equals(operand.get("kind"))) {
                if (!(operand.get("value") instanceof Number)) throw invalid("运算参数必须为数值");
                var number = decimal(operand.get("value"));
                if (Set.of("DIVIDE", "MODULO").contains(function) && number.signum() == 0) throw invalid("除数不能为 0");
            }
        }
        if (function.equals("NULL_DEFAULT") && step.get("value") == null) throw invalid("空值替代需要提供非空默认值");
        if (function.equals("DATE_ISO") && !DATES.contains(String.valueOf(step.get("format")))) throw invalid("请选择日期来源格式");
        if (function.equals("ROUND") && (!(step.get("digits") instanceof Number n) || n.doubleValue() != n.intValue() || n.intValue() < 0 || n.intValue() > 12)) throw invalid("小数位数需要在 0 到 12 之间");
        if (function.equals("MATCHES")) {
            if (!(step.get("pattern") instanceof String pattern) || pattern.isEmpty() || pattern.length() > 1024) throw invalid("匹配格式为空或过长");
            Pattern.compile(pattern);
        }
        return function;
    }
    private static Object jsonValue(Object value, Map<String, Object> step) {
        try {
            if (!(value instanceof String || value instanceof Map<?, ?> || value instanceof List<?>)) throw invalid("JSON 取值需要 JSON 文本、对象或列表");
            JsonNode root = value instanceof String text ? JSON.readTree(text) : JSON.valueToTree(value);
            JsonNode selected = root == null ? null : root.at(JsonPointer.compile((String) step.get("path")));
            if (selected == null || selected.isMissingNode()) throw invalid("JSON 路径不存在");
            return new FieldSchema(object(step.get("schema"))).projectOutput(JSON.convertValue(selected, Object.class));
        } catch (com.fasterxml.jackson.core.JsonProcessingException failure) { throw invalid("来源不是有效的 JSON 文本"); }
    }
    private static BigDecimal calculate(String function, Object value, Object operand) {
        if (!(value instanceof Number) || !(operand instanceof Number)) throw invalid("数值运算需要两个非空数值");
        var left = decimal(value); var right = decimal(operand);
        if (Set.of("DIVIDE", "MODULO").contains(function) && right.signum() == 0) throw invalid("除数不能为 0");
        return safeNumber(switch (function) {
            case "ADD" -> left.add(right);
            case "SUBTRACT" -> left.subtract(right);
            case "MULTIPLY" -> left.multiply(right);
            case "DIVIDE" -> left.divide(right, 12, RoundingMode.HALF_UP);
            case "MODULO" -> left.remainder(right);
            default -> throw invalid("运算不可用");
        });
    }
    private static boolean jsonSensitive(Map<String, Object> schema, JsonPointer path) {
        if (Boolean.TRUE.equals(schema.get("x-sensitive"))) return true;
        if (path.matches()) return sensitiveTree(schema);
        Object child = "array".equals(type(schema)) ? schema.get("items") : object(schema.getOrDefault("properties", Map.of())).get(path.getMatchingProperty());
        return child instanceof Map<?, ?> && jsonSensitive(object(child), path.tail());
    }
    private static boolean sensitiveTree(Object value) {
        return value instanceof Map<?, ?> map && (Boolean.TRUE.equals(map.get("x-sensitive")) || map.values().stream().anyMatch(FlowTransforms::sensitiveTree));
    }
    @SuppressWarnings("unchecked") private static Map<String, Object> object(Object value) {
        if (!(value instanceof Map<?, ?> map) || map.keySet().stream().anyMatch(k -> !(k instanceof String))) throw invalid("处理参数需要对象");
        return (Map<String, Object>) map;
    }
    private static BigDecimal decimal(Object value) {
        if (!(value instanceof String || value instanceof Number)) throw invalid("需要文本或数值");
        String text = value instanceof Number ? plainText(new BigDecimal(value.toString()), 128) : value.toString();
        if (text.length() > 128 || !text.matches("[+-]?(?:[0-9]+(?:\\.[0-9]+)?|\\.[0-9]+)")) throw invalid("数值格式无效，请先清洗文本");
        var number = new BigDecimal(text);
        if (number.precision() > 38 || Math.abs(number.scale()) > 18) throw invalid("数值超过精度限制"); return number;
    }
    private static BigDecimal safeNumber(BigDecimal number) {
        var stripped = number.stripTrailingZeros();
        if (stripped.precision() > 15 || stripped.abs().compareTo(new BigDecimal("9007199254740991")) > 0) throw invalid("数值超出安全精度，请使用精确小数文本"); return number;
    }
    private static String scalarText(Object value) { if (!(value instanceof String || value instanceof Number || value instanceof Boolean)) throw invalid("需要标量值"); return value instanceof BigDecimal d ? plainText(d, 65536) : value.toString(); }
    private static String plainText(BigDecimal number, int limit) {
        // Check the expanded length before allocation; a short JSON exponent can encode gigabytes of zeros.
        long scale = number.scale(), precision = number.precision();
        long length = scale <= 0 ? (number.signum() == 0 ? 1 : precision - scale)
                : Math.max(precision + 1, scale + 2);
        if (number.signum() < 0) length++;
        if (length > limit) throw invalid("数值展开超过长度限制");
        return number.toPlainString();
    }
    private static boolean bool(Object value) { if (value instanceof Boolean b) return b; if (value.equals("true")) return true; if (value.equals("false")) return false; throw invalid("布尔文本只能是 true 或 false"); }
    private static String text(Object value) { if (!(value instanceof String s)) throw invalid("需要文本值"); return s; }
    private static String type(Map<String, Object> schema) { Object type = schema.get("type"); return type instanceof List<?> types ? types.stream().map(String::valueOf).filter(t -> !t.equals("null")).findFirst().orElse("") : String.valueOf(type); }
    private static IllegalArgumentException invalid(String message) { return new IllegalArgumentException(message); }
}
