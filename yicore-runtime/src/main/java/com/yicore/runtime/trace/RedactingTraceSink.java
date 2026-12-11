/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.trace;

import com.yicore.runtime.error.ExecutionError;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

public final class RedactingTraceSink implements TraceSink {
    public static final String REDACTED = "[REDACTED]";

    private final TraceSink delegate;
    private final int maxStringLength;

    public RedactingTraceSink(TraceSink delegate, int maxStringLength) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        if (maxStringLength <= 0) {
            throw new IllegalArgumentException("maxStringLength must be greater than zero");
        }
        this.maxStringLength = maxStringLength;
    }

    @Override
    public void accept(TraceEvent event) {
        Objects.requireNonNull(event, "event");
        delegate.accept(new TraceEvent(
                event.sequence(),
                event.type(),
                event.executionId(),
                event.chainCode(),
                event.chainVersion(),
                event.nodeId(),
                event.timestamp(),
                event.attempt(),
                event.durationMs(),
                redactMap(event.details()),
                redactError(event.error())
        ));
    }

    private ExecutionError redactError(ExecutionError error) {
        if (error == null) {
            return null;
        }
        return new ExecutionError(
                error.code(),
                truncate(error.message()),
                error.nodeId(),
                error.componentCode(),
                error.category(),
                error.retryable(),
                redactMap(error.details()),
                error.suppressedErrors().stream().map(this::redactError).toList()
        );
    }

    private Map<String, Object> redactMap(Map<String, Object> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> copy = new LinkedHashMap<>();
        source.forEach((key, value) -> copy.put(key, isSensitive(key) ? REDACTED : redactValue(value)));
        return copy;
    }

    private Object redactValue(Object value) {
        if (value instanceof String string) {
            return truncate(string);
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> converted = new LinkedHashMap<>();
            map.forEach((key, nested) -> {
                String keyText = Objects.toString(key);
                converted.put(keyText, isSensitive(keyText) ? REDACTED : redactValue(nested));
            });
            return converted;
        }
        if (value instanceof List<?> list) {
            List<Object> copy = new ArrayList<>(list.size());
            list.forEach(item -> copy.add(redactValue(item)));
            return copy;
        }
        return value;
    }

    private String truncate(String value) {
        if (value == null || value.length() <= maxStringLength) {
            return value;
        }
        return value.substring(0, maxStringLength);
    }

    private static boolean isSensitive(String key) {
        String normalized = key.toLowerCase(Locale.ROOT);
        return normalized.contains("password")
                || normalized.contains("passwd")
                || normalized.contains("token")
                || normalized.contains("secret")
                || normalized.contains("authorization")
                || normalized.contains("apikey")
                || normalized.contains("api_key")
                || normalized.contains("credential")
                || normalized.contains("passphrase")
                || normalized.contains("privatekey")
                || normalized.contains("private_key")
                || normalized.contains("signature");
    }
}
