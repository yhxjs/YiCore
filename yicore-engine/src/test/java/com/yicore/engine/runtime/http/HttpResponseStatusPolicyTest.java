/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.http;

import com.yicore.engine.runtime.error.ComponentProcessingFailure;
import com.yicore.engine.runtime.http.transport.OutboundHttpTransport;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HttpResponseStatusPolicyTest {
    @Test
    void failureSummaryRedactsDecodedJsonKeysAndNestedNonStringCredentials() {
        String escapedKey = "pass" + "\\u0077" + "ord";
        String body = "{\"" + escapedKey + "\":\"synthetic-password\","
                + "\"client_secret\":{\"value\":\"synthetic-client\"},\"api_key\":123456,"
                + "\"resourceId\":42}";
        var response = new OutboundHttpTransport.Response(503, body);

        ComponentProcessingFailure failure = assertThrows(ComponentProcessingFailure.class,
                () -> HttpResponseStatusPolicy.requireSuccessful(response));
        String summary = failure.getCause().getMessage();

        assertTrue(summary.contains("HTTP 503"));
        assertTrue(summary.contains("resourceId"));
        assertFalse(summary.contains("synthetic-") || summary.contains("123456"));
        assertTrue(summary.getBytes(StandardCharsets.UTF_8).length <= 1_024);
    }
}
