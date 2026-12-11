/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.trace;

import com.yicore.runtime.contract.FieldSchema;
import com.yicore.runtime.value.CanonicalJsonSize;
import com.yicore.runtime.value.PlainJsonValues;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BiConsumer;

/** Attempt-local, schema-redacted snapshots. Late timed-out workers cannot publish values. */
public final class NodeDataCapture {
    private Map<String, Object> input;
    private Map<String, Object> output;
    private final java.util.List<Map<String, Object>> decisions = new java.util.ArrayList<>();
    private boolean closed;

    public static NodeDataCapture disabled() {
        var capture = new NodeDataCapture(); capture.closed = true; return capture;
    }
    public synchronized void input(FieldSchema schema, Object value) {
        if (!closed) input = snapshot(schema, value);
    }
    public synchronized void output(FieldSchema schema, Object value) {
        if (!closed) output = snapshot(schema, value);
    }
    public synchronized void decision(Map<String, Object> details) {
        if (!closed && decisions.size() < 100) decisions.add(PlainJsonValues.immutableMapCopy(details));
    }
    public synchronized void finish(boolean committed, BiConsumer<TraceEventType, Map<String, Object>> emit) {
        if (closed) return;
        closed = true;
        if (committed) decisions.forEach(details -> emit.accept(TraceEventType.DECISION_EVALUATED, details));
        if (input != null) emit.accept(TraceEventType.NODE_INPUT, input);
        if (committed && output != null) emit.accept(TraceEventType.NODE_OUTPUT, output);
        input = null; output = null; decisions.clear();
    }
    private static Map<String, Object> snapshot(FieldSchema schema, Object value) {
        try {
            if (schema == null) return Map.of("omitted", true);
            Object safe = redactContainers(schema.definition(), schema.redact(value));
            if (CanonicalJsonSize.utf8Bytes(safe, null) > 8192) return Map.of("omitted", true);
            var details = new LinkedHashMap<String, Object>();
            details.put("value", PlainJsonValues.immutableCopy(safe));
            return details;
        } catch (RuntimeException invalid) { return Map.of("omitted", true); }
    }
    // Validation failures may contain objects where a scalar was declared. Do not log their undeclared fields.
    private static Object redactContainers(Map<?, ?> schema, Object value) {
        Object type = schema.get("type");
        if (value instanceof Map<?, ?> values) {
            if (!("object".equals(type) || type instanceof java.util.List<?> types && types.contains("object"))) return "[UNEXPECTED_OBJECT]";
            var result = new LinkedHashMap<String, Object>();
            if (schema.get("properties") instanceof Map<?, ?> fields) fields.forEach((name, field) -> {
                if (field instanceof Map<?, ?> nested && values.containsKey(name)) result.put(String.valueOf(name), redactContainers(nested, values.get(name)));
            });
            return result;
        }
        if (value instanceof java.util.List<?> values) {
            if (!(schema.get("items") instanceof Map<?, ?> item)) return "[UNEXPECTED_ARRAY]";
            return values.stream().map(entry -> redactContainers(item, entry)).toList();
        }
        return value;
    }
}
