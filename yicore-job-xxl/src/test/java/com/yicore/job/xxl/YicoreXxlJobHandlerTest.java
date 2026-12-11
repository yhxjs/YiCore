/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.job.xxl;

import com.fasterxml.jackson.databind.ObjectMapper;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.xxl.job.core.context.XxlJobContext;
import com.yicore.common.job.JobHandler;
import com.yicore.common.job.JobTriggerSpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class YicoreXxlJobHandlerTest {

    @TempDir
    Path logDirectory;

    @AfterEach
    void clearContext() {
        XxlJobContext.setXxlJobContext(null);
    }

    @Test
    void handlerDelegatesPersistentIdentityAndReportsSuccess() {
        AtomicReference<JobTriggerSpec> seen = new AtomicReference<>();
        XxlJobContext context = context(envelope("k", "c", "{}"));
        XxlJobContext.setXxlJobContext(context);
        YicoreXxlJobHandler handler = new YicoreXxlJobHandler(new ObjectMapper(), seen::set);

        handler.yicoreChainHandler();

        assertEquals("k", seen.get().getJobKey());
        assertEquals("c", seen.get().getChainCode());
        assertEquals(7L, seen.get().getTriggerId());
        assertEquals(XxlJobContext.HANDLE_CODE_SUCCESS, context.getHandleCode());
        assertTrue(context.getHandleMsg().contains("jobId=1"));
    }

    @Test
    void handler_reportsStableRuntimeFailureAndNeverSuccess() {
        XxlJobContext context = context(envelope("fail", "orders", "{}"));
        XxlJobContext.setXxlJobContext(context);
        YicoreXxlJobHandler handler = new YicoreXxlJobHandler(
                new ObjectMapper(),
                spec -> {
                    throw new IllegalStateException("YC-RUNTIME-TIMEOUT: deadline exceeded");
                });

        handler.yicoreChainHandler();

        assertEquals(XxlJobContext.HANDLE_CODE_FAIL, context.getHandleCode());
        assertTrue(context.getHandleMsg().startsWith("YC-RUNTIME-"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "my-chain", "", "{\"jobKey\":\"k\",\"chainCode\":\"c\"}",
            "{\"jobKey\":\"missing-target\"}", "{\"jobKey\":\"missing-id\",\"chainId\":404}",
            "{\"_yicoreExecutorParamVersion\":1,\"trigger\":{\"jobKey\":\"reused\",\"chainCode\":\"orders\"},\"paramsJson\":\"{}\"}",
            "{\"_yicoreExecutorParamVersion\":2,\"trigger\":{\"jobKey\":\"reused\"},\"paramsJson\":\"{}\"}",
            "{\"_yicoreExecutorParamVersion\":2,\"trigger\":{\"triggerId\":0,\"jobKey\":\"reused\"},\"paramsJson\":\"{}\"}",
            "{\"_yicoreExecutorParamVersion\":2,\"trigger\":{\"triggerId\":1.5,\"jobKey\":\"reused\"},\"paramsJson\":\"{}\"}",
            "{\"_yicoreExecutorParamVersion\":2,\"trigger\":{\"triggerId\":9223372036854775808,\"jobKey\":\"reused\"},\"paramsJson\":\"{}\"}",
            "{\"_yicoreExecutorParamVersion\":2,\"trigger\":{\"chainCode\":\"orders\"},\"paramsJson\":null}",
            "{\"_yicoreExecutorParamVersion\":2,\"trigger\":null,\"paramsJson\":null}",
            "{\"_yicoreExecutorParamVersion\":2,\"trigger\":{\"triggerId\":7,\"jobKey\":\"orders\",\"chainCode\":\"orders\"},\"paramsJson\":{\"chainCode\":\"wrong\"}}",
            "{\"_yicoreExecutorParamVersion\":4294967297,\"trigger\":{\"jobKey\":\"orders\"},\"paramsJson\":null}",
            "{\"_yicoreExecutorParamVersion\":2,\"trigger\":{\"triggerId\":7,\"chainCode\":\"orders\"},\"paramsJson\":null}",
            "{\"_yicoreExecutorParamVersion\":2,\"trigger\":{\"triggerId\":7,\"jobKey\":\"orders\",\"chainId\":12.5},\"paramsJson\":null}",
            "{\"_yicoreExecutorParamVersion\":2,\"trigger\":{\"triggerId\":7,\"jobKey\":\"orders\",\"chainCode\":{}},\"paramsJson\":null}"
    })
    void invalidEnvelopeIsRejectedWithoutInvokingTheJob(String param) {
        AtomicReference<JobTriggerSpec> seen = new AtomicReference<>();
        YicoreXxlJobHandler handler = new YicoreXxlJobHandler(new ObjectMapper(), seen::set);
        assertThrows(IllegalArgumentException.class, () -> handler.parseSpec(param));

        XxlJobContext context = context(param);
        XxlJobContext.setXxlJobContext(context);
        handler.yicoreChainHandler();

        assertEquals(XxlJobContext.HANDLE_CODE_FAIL, context.getHandleCode());
        assertTrue(context.getHandleMsg().startsWith("YC-XXL-HANDLER-FAILED"));
        assertNull(seen.get());
    }

    @Test
    void handlerLogsOnlyControlledExecutionIdentifierForLargeBusinessPayload() throws Exception {
        String secret = "synthetic-password-xyz";
        String email = "synthetic-person@example.test";
        String largeValue = "private-payload".repeat(10000);
        String param = envelope("ok", "orders", new ObjectMapper().writeValueAsString(java.util.Map.of("password", secret, "email", email, "data", largeValue)));

        String captured = invokeWithCapturedLogs(param, spec -> {});

        assertTrue(captured.contains("jobId=1"));
        assertFalse(captured.contains(secret));
        assertFalse(captured.contains(email));
        assertFalse(captured.contains("private-payload"));
        assertTrue(captured.length() < 2000);
    }

    @Test
    void handlerParseFailureDoesNotLeakMalformedPayloadIntoLogsOrFailureMessage() throws Exception {
        String secret = "synthetic-password-xyz";
        String email = "synthetic-person@example.test";
        String param = "{\"password\":\"" + secret + "\",\"email\":\"" + email + "\",\"broken\":";

        String captured = invokeWithCapturedLogs(param, spec -> fail("must not execute malformed params"));

        assertFalse(captured.contains(secret));
        assertFalse(captured.contains(email));
        assertEquals(XxlJobContext.HANDLE_CODE_FAIL, XxlJobContext.getXxlJobContext().getHandleCode());
    }

    @Test
    void handlerDelegateFailureDoesNotLogExceptionPayloadAndRetainsRuntimeCode() throws Exception {
        String secret = "synthetic-password-xyz";
        String email = "synthetic-person@example.test";

        String captured = invokeWithCapturedLogs(envelope("fail", "orders", "{}"),
                spec -> { throw new IllegalStateException("YC-RUNTIME-TIMEOUT: " + secret + " " + email); });

        assertFalse(captured.contains(secret));
        assertFalse(captured.contains(email));
        assertTrue(XxlJobContext.getXxlJobContext().getHandleMsg().startsWith("YC-RUNTIME-TIMEOUT"));
    }

    @Test
    void handlerDoesNotTreatArbitraryExceptionTextAsControlledRuntimeCode() throws Exception {
        String secret = "SYNTHETIC_PASSWORD_XYZ";

        String captured = invokeWithCapturedLogs(envelope("fail", "orders", "{}"),
                spec -> { throw new IllegalStateException("YC-RUNTIME-" + secret + ": failed"); });

        assertFalse(captured.contains(secret));
        assertTrue(XxlJobContext.getXxlJobContext().getHandleMsg().startsWith("YC-XXL-HANDLER-FAILED"));
    }

    private static String envelope(String key, String chain, String params) {
        try {
            return new ObjectMapper().writeValueAsString(java.util.Map.of("_yicoreExecutorParamVersion", 2,
                    "trigger", java.util.Map.of("triggerId", 7, "jobKey", key, "chainCode", chain), "paramsJson", params));
        } catch (Exception failure) { throw new AssertionError(failure); }
    }

    private String invokeWithCapturedLogs(String param, JobHandler delegate) throws Exception {
        Path file = logDirectory.resolve("job.log");
        XxlJobContext context = new XxlJobContext(1L, param, file.toString(), 0, 1);
        XxlJobContext.setXxlJobContext(context);
        Logger logger = (Logger) LoggerFactory.getLogger(YicoreXxlJobHandler.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            new YicoreXxlJobHandler(new ObjectMapper(), delegate).yicoreChainHandler();
            StringBuilder captured = new StringBuilder(Files.readString(file));
            for (ILoggingEvent event : appender.list) {
                captured.append(event.getFormattedMessage());
                if (event.getThrowableProxy() != null) {
                    captured.append(event.getThrowableProxy().getMessage());
                }
            }
            return captured.append(context.getHandleMsg()).toString();
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    private static XxlJobContext context(String param) {
        return new XxlJobContext(1L, param, null, 0, 1);
    }
}
