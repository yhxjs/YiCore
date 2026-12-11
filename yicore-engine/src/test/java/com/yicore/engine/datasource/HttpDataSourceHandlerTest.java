/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.datasource;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.runtime.error.ComponentFailureKind;
import com.yicore.engine.runtime.error.ComponentProcessingFailure;
import com.yicore.engine.runtime.http.transport.OutboundHttpTargetRejectedException;
import com.yicore.engine.runtime.http.transport.OutboundHttpTransport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HttpDataSourceHandlerTest {
    private static final String CONFIG = "{\"url\":\"https://93.184.216.34\",\"method\":\"GET\"}";

    @Test
    void ioTransportFailureIsRetryable() {
        OutboundHttpTransport transport = request -> {
            throw new IllegalStateException("wrapped", new IOException("network"));
        };

        ComponentProcessingFailure failure = assertFailure(handler(transport), CONFIG);

        assertEquals(ComponentFailureKind.TRANSPORT, failure.kind());
        assertTrue(failure.retryable());
    }

    @Test
    void ordinaryTransportAndConfigurationFailuresAreNonRetryable() {
        OutboundHttpTransport transport = request -> {
            throw new IllegalStateException("permanent");
        };

        ComponentProcessingFailure transportFailure = assertFailure(handler(transport), CONFIG);
        ComponentProcessingFailure configFailure = assertFailure(
                handler(request -> {
                    throw new OutboundHttpTargetRejectedException();
                }),
                "{\"url\":\"not-a-url\"}");

        assertEquals(ComponentFailureKind.TRANSPORT, transportFailure.kind());
        assertFalse(transportFailure.retryable());
        assertEquals(ComponentFailureKind.CONFIGURATION, configFailure.kind());
        assertFalse(configFailure.retryable());
    }

    @Test
    void multiNodeCauseCycleTerminatesAsNonRetryable() {
        GuardedCause first = new GuardedCause();
        GuardedCause second = new GuardedCause();
        first.next(second);
        second.next(first);

        ComponentProcessingFailure failure = assertFailure(handler(request -> {
            throw first;
        }), CONFIG);

        assertEquals(ComponentFailureKind.TRANSPORT, failure.kind());
        assertFalse(failure.retryable());
    }

    @Test
    void classifiesTargetRejectionFromUnifiedTransport() {
        boolean[] called = {false};
        HttpDataSourceHandler handler = handler(request -> {
            called[0] = true;
            throw new OutboundHttpTargetRejectedException();
        });

        ComponentProcessingFailure privateFailure = assertFailure(
                handler,
                "{\"url\":\"http://127.0.0.1\",\"method\":\"GET\"}");
        ComponentProcessingFailure dynamicFailure = assertThrows(
                ComponentProcessingFailure.class,
                () -> handler.fetch(
                        "{\"url\":\"https://${host}\",\"method\":\"GET\"}",
                        Map.of("host", "93.184.216.34"), 5_000));

        assertEquals(ComponentFailureKind.CONFIGURATION, privateFailure.kind());
        assertFalse(privateFailure.retryable());
        assertEquals(ComponentFailureKind.CONFIGURATION, dynamicFailure.kind());
        assertFalse(dynamicFailure.retryable());
        assertTrue(called[0]);
    }

    @Test
    void buildsUnifiedTransportRequestWithBoundedDefaults() {
        AtomicReference<OutboundHttpTransport.Request> captured = new AtomicReference<>();
        HttpDataSourceHandler handler = handler(request -> {
            captured.set(request);
            return new OutboundHttpTransport.Response(200, "\"ok\"");
        });

        Object result = handler.fetch(
                "{\"url\":\"https://example.test/${id}\",\"method\":\"GET\"}",
                Map.of("id", 7), 5_000);

        assertEquals("ok", result);
        assertEquals(OutboundHttpTransport.Purpose.HTTP_DATA_SOURCE,
                captured.get().purpose());
        assertEquals("https://example.test/${id}", captured.get().urlTemplate());
        assertEquals("https://example.test/7", captured.get().resolvedUrl());
        assertEquals(5_000, captured.get().connectTimeoutMs());
        assertEquals(5_000, captured.get().requestTimeoutMs());
        assertEquals(OutboundHttpTransport.ResponseMode.BOUNDED_BODY,
                captured.get().responseMode());
    }

    @Test
    void remainingBudgetBoundsConnectionAndWholeRequest() {
        AtomicReference<OutboundHttpTransport.Request> captured = new AtomicReference<>();
        HttpDataSourceHandler handler = handler(request -> {
            captured.set(request);
            return new OutboundHttpTransport.Response(200, "\"ok\"");
        });

        assertEquals("ok", handler.fetch(CONFIG, Map.of(), 200L));
        assertEquals(200, captured.get().connectTimeoutMs());
        assertEquals(200, captured.get().requestTimeoutMs());

        assertEquals("ok", handler.fetch(CONFIG, Map.of(), 20_000L));
        assertEquals(10_000, captured.get().connectTimeoutMs());
        assertEquals(10_000, captured.get().requestTimeoutMs());
    }

    @Test
    void exhaustedBudgetFailsBeforeTransport() {
        boolean[] called = {false};
        HttpDataSourceHandler handler = handler(request -> {
            called[0] = true;
            return new OutboundHttpTransport.Response(200, "ok");
        });

        for (long budget : new long[]{0L, -1L}) {
            ComponentProcessingFailure failure = assertThrows(ComponentProcessingFailure.class,
                    () -> handler.fetch(CONFIG, Map.of(), budget));
            assertEquals(ComponentFailureKind.EXECUTION, failure.kind());
            assertFalse(failure.retryable());
        }
        assertFalse(called[0]);
    }

    private static HttpDataSourceHandler handler(OutboundHttpTransport transport) {
        return new HttpDataSourceHandler(new ObjectMapper(), transport);
    }

    @ParameterizedTest
    @ValueSource(strings = {"<html>login</html>", "{\"broken\":", "{\"ok\":true} trailing", "{\"ok\":true} {}"})
    void rejectsMalformedOrTrailingJsonInsteadOfReturningText(String body) {
        var failure = assertFailure(handler(request ->
                new OutboundHttpTransport.Response(200, body)), CONFIG);
        assertEquals(ComponentFailureKind.EXECUTION, failure.kind());
        assertFalse(failure.retryable());
    }

    @Test
    void explicitTextModePreservesTheResponseBody() {
        var handler = handler(request -> new OutboundHttpTransport.Response(200, "{\"ok\":true}"));
        assertEquals("{\"ok\":true}", handler.fetch(
                "{\"url\":\"https://example.test\",\"responseType\":\"text\"}", Map.of(), 5_000));
    }

    @Test
    void invalidResponseTypeFailsBeforeTransport() {
        var handler = handler(request -> { throw new AssertionError("transport must not run"); });
        var failure = assertFailure(handler,
                "{\"url\":\"https://example.test\",\"responseType\":\"xml\"}");
        assertEquals(ComponentFailureKind.CONFIGURATION, failure.kind());
    }

    private static ComponentProcessingFailure assertFailure(
            HttpDataSourceHandler handler,
            String config
    ) {
        return assertThrows(ComponentProcessingFailure.class,
                () -> handler.fetch(config, Map.of(), 5_000));
    }

    private static final class GuardedCause extends RuntimeException {
        private Throwable next;
        private int reads;

        private void next(Throwable next) {
            this.next = next;
        }

        @Override
        public synchronized Throwable getCause() {
            if (++reads > 4) {
                throw new IllegalStateException("cause cycle was not terminated");
            }
            return next;
        }
    }

    @ParameterizedTest
    @CsvSource({"408, true", "429, true", "500, true", "503, true",
            "300, false", "400, false", "404, false"})
    void classifiesUnsuccessfulHttpStatus(int status, boolean retryable) {
        ComponentProcessingFailure failure = assertFailure(handler(request ->
                new OutboundHttpTransport.Response(status, "rejected")), CONFIG);
        assertEquals(ComponentFailureKind.EXECUTION, failure.kind());
        assertEquals(retryable, failure.retryable());
        assertTrue(failure.getCause().getMessage().contains("HTTP " + status));
    }
}
