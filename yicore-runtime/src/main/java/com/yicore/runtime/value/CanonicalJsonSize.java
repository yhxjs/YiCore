/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.value;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.yicore.runtime.error.ErrorCategory;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.error.ExecutionError;
import com.yicore.runtime.error.RuntimeFailure;

import java.util.List;
import java.util.Map;

/** Calculates deterministic UTF-8 sizes after enforcing the plain-JSON protocol boundary. */
public final class CanonicalJsonSize {
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);

    private CanonicalJsonSize() {
    }

    public static long utf8Bytes(Object value, String nodeId) {
        Object safeValue;
        try {
            safeValue = PlainJsonValues.immutableCopy(value);
        } catch (IllegalArgumentException failure) {
            throw serializationFailure(nodeId, failure);
        }
        try {
            return MAPPER.writeValueAsBytes(safeValue).length;
        } catch (JsonProcessingException failure) {
            throw serializationFailure(nodeId, failure);
        }
    }

    /**
     * 单个 map 条目的规范化字节数：len("key") + 1(冒号) + len(value)。
     * utf8Bytes(map) 与各条目之和的差值恰为 2(大括号) + (条目数-1)(逗号)，
     * 供执行上下文做增量预算记账（精确，非估算）。
     */
    public static long entryUtf8Bytes(String key, Object value, String nodeId) {
        try {
            byte[] keyBytes = MAPPER.writeValueAsBytes(key);
            Object safeValue = PlainJsonValues.immutableCopy(value);
            byte[] valueBytes = MAPPER.writeValueAsBytes(safeValue);
            return keyBytes.length + 1L + valueBytes.length;
        } catch (JsonProcessingException | IllegalArgumentException failure) {
            throw serializationFailure(nodeId, failure);
        }
    }

    private static RuntimeFailure serializationFailure(String nodeId, Throwable cause) {
        return new RuntimeFailure(new ExecutionError(
                ErrorCodes.RUNTIME_INTERNAL,
                "Runtime context serialization failed",
                nodeId,
                null,
                ErrorCategory.INTERNAL,
                false,
                Map.of(),
                List.of()
        ), cause);
    }
}
