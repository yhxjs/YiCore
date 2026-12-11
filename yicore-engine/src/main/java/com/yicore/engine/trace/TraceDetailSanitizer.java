/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.trace;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** Converts trace details to bounded JSON without persisting sensitive values. */
public final class TraceDetailSanitizer {
    private static final Set<String> CREDENTIAL_WORDS = Set.of(
            "secret", "token", "password", "passwd", "passphrase", "signature", "credential",
            "authorization", "cookie");
    private static final Set<String> KEY_ONLY_SENSITIVE_WORDS = Set.of(
            "exception", "stack");
    private static final Set<String> SENSITIVE_COMPACT_KEYS = Set.of(
            "scriptsource", "apikey", "accesskey", "privatekey", "clientsecret", "passphrase",
            "accesstoken");
    private static final String REDACTED = "[REDACTED]";
    private static final String TRUNCATED = "[TRUNCATED]";
    private static final String CREDENTIAL_NAME =
            "(?:" + String.join("|", CREDENTIAL_WORDS)
                    + "|pass[-_]?phrase|api[-_]?key|access[-_]?key|access[-_]?token|"
                    + "private[-_]?key|client[-_]?secret)";
    private static final Pattern JAVA_EXCEPTION_TYPE = Pattern.compile(
            "(?:[A-Za-z_$][\\w$]*\\.)*[A-Z_$][\\w$]*(?:Exception|Error|Throwable)\\b\\s*:?\\s*");
    private static final Pattern STACK_TRACE_LINE = Pattern.compile(
            "(?m)^[\\t ]*(?:at\\s+(?:[\\w$.-]+(?:@[\\w$+.-]+)?/){0,2}"
                    + "(?:[\\w$]+\\.)+[\\w$<>]+\\([^\\r\\n]*\\)"
                    + "|\\.\\.\\.\\s+\\d+\\s+more)[\\t ]*(?:\\R|$)");
    private static final Pattern AUTHENTICATION_HEADER_VALUE = Pattern.compile(
            "(?im)^([\\t ]*(?:authorization|cookie|set-cookie)[\\t ]*:[\\t ]*)"
                    + "[^\\r\\n]*$");
    private static final Pattern AUTHORIZATION_VALUE = Pattern.compile(
            "(?i)(\\bauthorization\\b[\\t ]*[:=][\\t ]*"
                    + "[A-Za-z][A-Za-z0-9._~+/-]*[\\t ]+)[^\\s,;\"']+");
    private static final Pattern CREDENTIAL_ASSIGNMENT = Pattern.compile(
            "(?i)(\\b" + CREDENTIAL_NAME + "\\b[\"']?[\\t ]*[:=][\\t ]*)"
                    + "(?:\"(?:\\\\.|[^\"\\\\\\r\\n])*+\""
                    + "|'(?:\\\\.|[^'\\\\\\r\\n])*+'|[^\\s,;&#]+)");
    private static final Pattern KEY_WORD_BOUNDARY = Pattern.compile(
            "(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])|[^A-Za-z0-9]+");

    private final ObjectMapper json;
    private final int maxDepth;
    private final int maxBytes;

    public TraceDetailSanitizer(ObjectMapper json) {
        this(json, 8, 16_384);
    }

    public TraceDetailSanitizer(ObjectMapper json, int maxDepth, int maxBytes) {
        this.json = Objects.requireNonNull(json, "json");
        if (maxDepth <= 0 || maxBytes <= 0) {
            throw new IllegalArgumentException("trace detail limits must be positive");
        }
        this.maxDepth = maxDepth;
        this.maxBytes = maxBytes;
    }

    public String sanitize(Object value) {
        Object safe = copy(value, 0);
        try {
            String serialized = json.writeValueAsString(safe);
            if (serialized.getBytes(StandardCharsets.UTF_8).length <= maxBytes) {
                return serialized;
            }
            String marker = json.writeValueAsString(TRUNCATED);
            if (marker.getBytes(StandardCharsets.UTF_8).length <= maxBytes) {
                return marker;
            }
            return maxBytes >= 2 ? "\"\"" : "0";
        } catch (JsonProcessingException failure) {
            return "{}";
        }
    }

    public String sanitizeText(String value, int maxTextBytes) {
        if (value == null) {
            return null;
        }
        if (maxTextBytes <= 0) {
            throw new IllegalArgumentException("maxTextBytes must be positive");
        }
        String firstLine = JAVA_EXCEPTION_TYPE.matcher(value.split("\\R", 2)[0])
                .replaceAll(REDACTED + " ");
        return truncateUtf8(redactCredentials(firstLine), maxTextBytes);
    }

    private Object copy(Object value, int depth) {
        if (value == null || value instanceof Number || value instanceof Boolean) {
            return value;
        }
        if (value instanceof String text) {
            return sanitizeStructuredText(text);
        }
        if (depth >= maxDepth) {
            return TRUNCATED;
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> safe = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String key = String.valueOf(entry.getKey());
                safe.put(key, sensitive(key) ? REDACTED : copy(entry.getValue(), depth + 1));
            }
            return safe;
        }
        if (value instanceof Iterable<?> iterable) {
            List<Object> safe = new ArrayList<>();
            for (Object item : iterable) {
                safe.add(copy(item, depth + 1));
            }
            return safe;
        }
        if (value.getClass().isArray()) {
            int length = java.lang.reflect.Array.getLength(value);
            List<Object> safe = new ArrayList<>(length);
            for (int index = 0; index < length; index++) {
                safe.add(copy(java.lang.reflect.Array.get(value, index), depth + 1));
            }
            return safe;
        }
        return "[UNSUPPORTED]";
    }

    private static String sanitizeStructuredText(String value) {
        String withoutStack = STACK_TRACE_LINE.matcher(value).replaceAll("");
        String withoutException = JAVA_EXCEPTION_TYPE.matcher(withoutStack)
                .replaceAll(REDACTED + " ");
        return redactCredentials(withoutException);
    }

    private static boolean sensitive(String key) {
        List<String> words = java.util.Arrays.stream(KEY_WORD_BOUNDARY.split(key))
                .filter(word -> !word.isEmpty())
                .map(word -> word.toLowerCase(Locale.ROOT))
                .toList();
        if (words.stream().anyMatch(CREDENTIAL_WORDS::contains)
                || words.stream().anyMatch(KEY_ONLY_SENSITIVE_WORDS::contains)) {
            return true;
        }
        String compact = String.join("", words);
        return compact.equals("source") || SENSITIVE_COMPACT_KEYS.contains(compact);
    }

    private static String redactCredentials(String value) {
        String withoutHeaders = AUTHENTICATION_HEADER_VALUE.matcher(value)
                .replaceAll("$1" + REDACTED);
        String withoutAuthorization = AUTHORIZATION_VALUE.matcher(withoutHeaders)
                .replaceAll("$1" + REDACTED);
        return CREDENTIAL_ASSIGNMENT.matcher(withoutAuthorization)
                .replaceAll("$1" + REDACTED);
    }

    static String truncateUtf8(String value, int maxBytes) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= maxBytes) {
            return value;
        }
        int suffixBytes = TRUNCATED.getBytes(StandardCharsets.UTF_8).length;
        if (suffixBytes >= maxBytes) {
            return prefixUtf8(TRUNCATED, maxBytes);
        }
        int limit = Math.max(0, maxBytes - suffixBytes);
        int end = 0;
        int used = 0;
        while (end < value.length()) {
            int codePoint = value.codePointAt(end);
            int width = new String(Character.toChars(codePoint))
                    .getBytes(StandardCharsets.UTF_8).length;
            if (used + width > limit) {
                break;
            }
            used += width;
            end += Character.charCount(codePoint);
        }
        return value.substring(0, end) + TRUNCATED;
    }

    private static String prefixUtf8(String value, int maxBytes) {
        int end = 0;
        int used = 0;
        while (end < value.length()) {
            int codePoint = value.codePointAt(end);
            int width = new String(Character.toChars(codePoint))
                    .getBytes(StandardCharsets.UTF_8).length;
            if (used + width > maxBytes) {
                break;
            }
            used += width;
            end += Character.charCount(codePoint);
        }
        return value.substring(0, end);
    }
}
