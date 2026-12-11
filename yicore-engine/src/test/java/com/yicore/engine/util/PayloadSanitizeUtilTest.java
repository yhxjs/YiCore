/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.util;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PayloadSanitizeUtilTest {

    @Test
    void maskPasswordAndTruncate() {
        String raw = "{\"password\":\"secret\",\"a\":\"" + "x".repeat(100) + "\"}";
        String out = PayloadSanitizeUtil.sanitizeAndTruncate(raw, 80);
        assertFalse(out.contains("secret"));
        assertTrue(out.length() <= 80 + 32); // 允许截断标记后缀
    }

    @Test
    void redactsAssignmentsAndAliasesInExceptionText() {
        String raw = "java.lang.IllegalStateException: failed password=synthetic-password "
                + "api_key=synthetic-api client_secret=synthetic-client "
                + "Authorization: Bearer synthetic-bearer resourceId=42\n"
                + "\tat com.example.Worker.run(Worker.java:1)";

        String safe = PayloadSanitizeUtil.sanitizeAndTruncate(raw, 1_024);

        for (String secret : new String[]{"synthetic-password", "synthetic-api",
                "synthetic-client", "synthetic-bearer", "IllegalStateException", "Worker.java"}) {
            assertFalse(safe.contains(secret), () -> "error text leaked: " + secret);
        }
        assertTrue(safe.contains("resourceId=42"));
    }

    @Test
    void parsesEscapedJsonKeysAndRedactsNonStringValuesRecursively() throws Exception {
        String escapedPassword = "pass" + "\\u0077" + "ord";
        String raw = "{\"" + escapedPassword + "\":\"synthetic-password\","
                + "\"nested\":[{\"api_key\":123456,\"client_secret\":{\"value\":\"synthetic-client\"},"
                + "\"authorization\":[\"synthetic-auth\"],\"resourceId\":42}],"
                + "\"message\":\"password=synthetic-message\"}";

        String safe = PayloadSanitizeUtil.sanitizeAndTruncate(raw, 0);
        var json = new ObjectMapper().readTree(safe);

        assertEquals("[REDACTED]", json.path("password").asText());
        assertEquals("[REDACTED]", json.path("nested").get(0).path("api_key").asText());
        assertEquals("[REDACTED]", json.path("nested").get(0).path("client_secret").asText());
        assertEquals("[REDACTED]", json.path("nested").get(0).path("authorization").asText());
        assertEquals(42, json.path("nested").get(0).path("resourceId").asInt());
        assertFalse(safe.contains("synthetic-") || safe.contains("123456"));
    }

    @Test
    void respectsUtf8BudgetIncludingTinyLimits() {
        for (int budget : new int[]{1, 8, 13, 14, 40, 80}) {
            String safe = PayloadSanitizeUtil.sanitizeAndTruncate("中😀".repeat(100), budget);
            assertTrue(safe.getBytes(StandardCharsets.UTF_8).length <= budget,
                    () -> "byte budget exceeded: " + budget);
            assertFalse(safe.contains("\uFFFD"));
        }
    }

    @Test
    void preservesCaseInsensitiveAccessTokenRedaction() {
        String raw = "{\"accesstoken\":\"synthetic-lower\",\"ACCESSTOKEN\":\"synthetic-upper\"}";

        String safe = PayloadSanitizeUtil.sanitizeAndTruncate(raw, 0);

        assertFalse(safe.contains("synthetic-lower") || safe.contains("synthetic-upper"));
    }

    @Test
    void redactsEscapedQuotesAndAccessTokenAliasesInTextAndQueries() {
        String raw = "password=\"prefix\\\"synthetic-double-suffix\" "
                + "client_secret='prefix\\'synthetic-single-suffix' "
                + "accessToken=synthetic-camel access_token=synthetic-snake "
                + "access-token=synthetic-kebab "
                + "https://example.test/run?accessToken=synthetic-query-camel"
                + "&access_token=synthetic-query-snake&access-token=synthetic-query-kebab"
                + "&resourceId=42";

        String safe = PayloadSanitizeUtil.sanitizeAndTruncate(raw, 4_096);

        assertFalse(safe.contains("synthetic-") || safe.contains("prefix"));
        assertTrue(safe.contains("resourceId=42"));
    }
}
