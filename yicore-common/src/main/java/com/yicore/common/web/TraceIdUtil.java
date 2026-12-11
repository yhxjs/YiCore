/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.common.web;

import org.slf4j.MDC;

import java.util.UUID;

public final class TraceIdUtil {

    public static final String TRACE_ID_KEY = "traceId";

    private TraceIdUtil() {
    }

    /**
     * 读取 MDC 中的 traceId；若不存在则生成 UUID 并写入 MDC。
     *
     * @return 当前或新创建的 traceId
     */
    public static String getOrCreate() {
        String existing = MDC.get(TRACE_ID_KEY);
        if (existing != null && !existing.isEmpty()) {
            return existing;
        }
        String created = newTraceId();
        MDC.put(TRACE_ID_KEY, created);
        return created;
    }

    /**
     * 生成 traceId：去连字符 UUID，同时作为 Runtime 的 executionId 来源。
     */
    public static String newTraceId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    public static void clear() {
        MDC.remove(TRACE_ID_KEY);
    }
}
