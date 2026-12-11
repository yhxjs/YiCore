/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.dataaccess;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class DataAccessDiagnosticsTest {
    @Test
    void failuresRemainDistinguishableWithoutMessagesOrThrowablePayloads() {
        Logger logger = (Logger) LoggerFactory.getLogger(DataAccessDiagnostics.class);
        var appender = new ListAppender<ILoggingEvent>();
        appender.start(); logger.addAppender(appender);
        String sensitive = "password=private-value SELECT confidential FROM records";
        try {
            var failures = List.of(new SQLException(sensitive, "28000", 1045),
                    new SQLTimeoutException(sensitive, "HY000", 0), new IllegalArgumentException(sensitive));
            for (var failure : failures)
                DataAccessDiagnostics.warn("datasource:execute", 7, 11L, 3L, "execution-123", new RuntimeException(sensitive, failure));
            assertEquals(3, appender.list.size());
            for (int i = 0; i < 3; i++) {
                var event = appender.list.get(i);
                String message = event.getFormattedMessage();
                assertTrue(message.contains("category=" + List.of("AUTHENTICATION", "TIMEOUT", "CONTRACT").get(i)));
                assertTrue(message.contains("connectionId=11 revision=3 traceId=execution-123"));
                assertFalse(message.contains(sensitive));
                assertNull(event.getThrowableProxy());
            }
            assertTrue(appender.list.getFirst().getFormattedMessage().contains("sqlState=28000 sqlErrorCode=1045"));
            DataAccessDiagnostics.warn("connection:test", 11, 11L, null, "injected\ntrace",
                    new SQLException(sensitive, "injected\nstate", 1));
            var invalid = appender.list.getLast().getFormattedMessage();
            assertTrue(invalid.contains("traceId=<invalid>"));
            assertTrue(invalid.contains("sqlState=<invalid>"));
            assertFalse(invalid.contains("\n"));
        } finally { logger.detachAppender(appender); appender.stop(); }
    }
}
