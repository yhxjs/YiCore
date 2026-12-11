/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.config;

import com.yicore.common.web.TraceIdUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class TraceIdFilterTest {

    private final TraceIdFilter filter = new TraceIdFilter();

    @AfterEach
    void tearDown() {
        TraceIdUtil.clear();
    }

    @Test
    void clearsTraceIdAfterTheRequestCompletes() throws Exception {
        List<String> observed = doRequest();

        assertEquals(1, observed.size());
        assertNull(MDC.get(TraceIdUtil.TRACE_ID_KEY));
    }

    @Test
    void doesNotLeakTraceIdIntoTheNextRequestOnTheSameThread() throws Exception {
        String first = doRequest().get(0);
        String second = doRequest().get(0);

        assertNotEquals(first, second);
    }

    @Test
    void discardsATraceIdLeftBehindByEarlierWorkOnTheThread() throws Exception {
        MDC.put(TraceIdUtil.TRACE_ID_KEY, "stale-trace-id");

        assertNotEquals("stale-trace-id", doRequest().get(0));
        assertNull(MDC.get(TraceIdUtil.TRACE_ID_KEY));
    }

    @Test
    void clearsTraceIdEvenWhenTheRequestFails() {
        try {
            filter.doFilter(
                    new MockHttpServletRequest("GET", "/api/boom"),
                    new MockHttpServletResponse(),
                    (request, response) -> {
                        TraceIdUtil.getOrCreate();
                        throw new IllegalStateException("boom");
                    });
        } catch (Exception expected) {
            // 异常必须照常抛出，仅验证 MDC 已清理
        }

        assertNull(MDC.get(TraceIdUtil.TRACE_ID_KEY));
    }

    private List<String> doRequest() throws Exception {
        List<String> observed = new ArrayList<>();
        filter.doFilter(
                new MockHttpServletRequest("GET", "/api/engine/interaction-config/consumers"),
                new MockHttpServletResponse(),
                (request, response) -> observed.add(TraceIdUtil.getOrCreate()));
        return observed;
    }
}
