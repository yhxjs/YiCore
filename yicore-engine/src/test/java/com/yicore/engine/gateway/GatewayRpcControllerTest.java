/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.gateway;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.exception.BizException;
import com.yicore.common.web.TraceIdUtil;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;

import static com.yicore.api.gateway.GatewayProtocol.KEY;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class GatewayRpcControllerTest {
    @Test
    void unexpectedFailuresAreCorrelatedWithoutLoggingCredentialsOrExceptionMessages() throws Exception {
        var service = mock(GatewayService.class);
        String sensitive = "private credential and SQL payload";
        when(service.byKey("audit-access")).thenThrow(new IllegalStateException(sensitive, new SQLException(sensitive)));
        var logger = (Logger) LoggerFactory.getLogger(GatewayRpcController.class);
        var appender = new ListAppender<ILoggingEvent>();
        appender.start(); logger.addAppender(appender);
        MDC.put(TraceIdUtil.TRACE_ID_KEY, "gateway-audit-123");
        try {
            var response = new GatewayRpcController(service, new ObjectMapper()).rpc(request());
            assertEquals(503, response.getStatusCode().value());
            String body = new String(response.getBody(), StandardCharsets.UTF_8);
            assertTrue(body.contains("UNAVAILABLE"));
            assertFalse(body.contains(sensitive));
            assertEquals(1, appender.list.size());
            var event = appender.list.getFirst();
            String log = event.getFormattedMessage();
            assertTrue(log.contains("traceId=gateway-audit-123"));
            assertTrue(log.contains("java.lang.IllegalStateException"));
            assertTrue(log.contains("java.sql.SQLException"));
            assertFalse(log.contains(sensitive));
            assertFalse(log.contains("audit-access"));
            assertNull(event.getThrowableProxy());
        } finally { TraceIdUtil.clear(); logger.detachAppender(appender); appender.stop(); }
    }

    @Test
    void expectedRejectionDoesNotGenerateAnInternalFailureDiagnostic() throws Exception {
        var service = mock(GatewayService.class);
        when(service.byKey("audit-access")).thenThrow(new BizException(401, "网关鉴权失败"));
        var logger = (Logger) LoggerFactory.getLogger(GatewayRpcController.class);
        var appender = new ListAppender<ILoggingEvent>();
        appender.start(); logger.addAppender(appender);
        try {
            assertEquals(401, new GatewayRpcController(service, new ObjectMapper()).rpc(request()).getStatusCode().value());
            assertTrue(appender.list.isEmpty());
        } finally { logger.detachAppender(appender); appender.stop(); }
    }

    private MockHttpServletRequest request() {
        var request = new MockHttpServletRequest();
        request.addHeader(KEY, "audit-access");
        request.setContent("{}".getBytes(StandardCharsets.UTF_8));
        return request;
    }
}
