/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.trace;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.runtime.trace.RedactingTraceSink;
import com.yicore.runtime.trace.TraceEvent;
import com.yicore.runtime.trace.TraceEventType;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TraceDetailSanitizerTest {
    @Test
    void persistentTraceRedactsCredentialAliasesAlreadyRedactedByTheRuntime() throws Exception {
        ObjectMapper json = new ObjectMapper();
        TraceDetailSanitizer sanitizer = new TraceDetailSanitizer(json);
        Map<String, Object> credentials = new LinkedHashMap<>();
        for (String key : new String[]{"passphrase", "keyPassphrase", "signature",
                "requestSignature", "password", "passwd", "accessToken", "accesstoken",
                "ACCESSTOKEN", "clientSecret",
                "authorization", "apiKey", "api_key", "credential", "privateKey", "private_key"}) {
            credentials.put(key, "sensitive-" + key);
        }
        List<TraceEvent> redacted = new ArrayList<>();
        new RedactingTraceSink(redacted::add, 4_096).accept(new TraceEvent(
                1, TraceEventType.NODE_STARTED, "trace-1", "orders", "1", "node-1",
                Instant.EPOCH, 0, 0, Map.of("nested", credentials), null));

        var persisted = json.readTree(sanitizer.sanitize(Map.of("nested", credentials)))
                .path("nested");
        Map<?, ?> runtime = (Map<?, ?>) redacted.getFirst().details().get("nested");

        for (String key : credentials.keySet()) {
            assertEquals(RedactingTraceSink.REDACTED, runtime.get(key));
            assertEquals(runtime.get(key), persisted.path(key).asText(),
                    () -> "persistent trace redaction drifted from runtime: " + key);
        }
    }

    @Test
    void redactsNestedPassphraseKeysAndStringAssignmentsIncludingWordVariants() throws Exception {
        ObjectMapper json = new ObjectMapper();
        TraceDetailSanitizer sanitizer = new TraceDetailSanitizer(json);
        String assignments = "passphrase=phrase-one passPhrase:phrase-two "
                + "pass_phrase=phrase-three pass-phrase=phrase-four signature=signature-five "
                + "resourceId=42";

        var value = json.readTree(sanitizer.sanitize(Map.of("nested", Map.of(
                "passPhrase", "phrase-camel", "pass_phrase", "phrase-snake",
                "pass-phrase", "phrase-kebab", "message", assignments)))).path("nested");
        String text = sanitizer.sanitizeText(assignments, 4_096);

        for (String key : new String[]{"passPhrase", "pass_phrase", "pass-phrase"}) {
            assertEquals("[REDACTED]", value.path(key).asText());
        }
        for (String secret : new String[]{"phrase-one", "phrase-two", "phrase-three",
                "phrase-four", "signature-five"}) {
            assertFalse(value.path("message").asText().contains(secret) || text.contains(secret),
                    () -> "credential assignment leaked: " + secret);
        }
        assertTrue(value.path("message").asText().contains("resourceId=42"));
        assertTrue(text.contains("resourceId=42"));
    }

    @Test
    void redactsWholeMultiValueAuthenticationHeaderLines() throws Exception {
        ObjectMapper json = new ObjectMapper();
        TraceDetailSanitizer sanitizer = new TraceDetailSanitizer(json, 4, 4_096);
        String headers = """
                Authorization: Digest username="digest-user", nonce="nonce-secret", response="response-secret"
                Authorization: AWS4-HMAC-SHA256 Credential=AKIDEXAMPLE/20260803/cn-north-1/service/aws4_request, SignedHeaders=host;x-yicore-date, Signature=aws-signature-secret
                Cookie: sid=sid-cookie-one; csrftoken=csrf-cookie-two
                Set-Cookie: session=session-cookie-three; Path=/private; HttpOnly
                resourceId=42
                X-Request-Id: request-7
                """;

        String value = sanitizer.sanitize(Map.of("headers", headers));
        String sanitized = json.readTree(value).path("headers").asText();

        for (String secret : new String[]{
                "digest-user", "nonce-secret", "response-secret", "AKIDEXAMPLE",
                "host;x-yicore-date", "aws-signature-secret", "sid-cookie-one",
                "csrf-cookie-two", "session-cookie-three", "/private", "HttpOnly"}) {
            assertFalse(sanitized.contains(secret), () -> "header value leaked: " + secret);
        }
        assertTrue(sanitized.contains("Authorization: [REDACTED]\n"));
        assertTrue(sanitized.contains("Cookie: [REDACTED]\n"));
        assertTrue(sanitized.contains("Set-Cookie: [REDACTED]\n"));
        assertTrue(sanitized.contains("resourceId=42\n"));
        assertTrue(sanitized.contains("X-Request-Id: request-7\n"));
    }

    @Test
    void ordinaryStringsRedactCredentialAssignmentsHeadersAndUrlQueries() throws Exception {
        ObjectMapper json = new ObjectMapper();
        TraceDetailSanitizer sanitizer = new TraceDetailSanitizer(json, 4, 4_096);
        String message = "password=pw-1 passwd:pw-2 token=tok-3 apiKey=api-4 "
                + "accessKey=access-5 privateKey=private-6 clientSecret=client-7 "
                + "secret=secret-8 credential=credential-9 Cookie: cookie-10 "
                + "clientsecret=compact-11 Authorization: Digest digest-12 "
                + "https://example.test/run?token=query-9&resourceId=42&apiKey=query-10";

        String value = sanitizer.sanitize(Map.of("message", message));
        String sanitized = json.readTree(value).path("message").asText();
        String text = sanitizer.sanitizeText(
                "Authorization: Basic basic-11", 1_024);

        for (String secret : new String[]{
                "pw-1", "pw-2", "tok-3", "api-4", "access-5", "private-6",
                "client-7", "secret-8", "credential-9", "cookie-10", "compact-11",
                "digest-12", "query-9", "query-10", "basic-11"}) {
            assertFalse(sanitized.contains(secret) || text.contains(secret),
                    () -> "credential leaked: " + secret);
        }
        assertTrue(sanitized.contains("resourceId=42"));
    }

    @Test
    void textCredentialsCoverAccessTokenAliasesAndEscapedQuotedValues() throws Exception {
        ObjectMapper json = new ObjectMapper();
        TraceDetailSanitizer sanitizer = new TraceDetailSanitizer(json);
        String text = "request failed password=\"prefix\\\"synthetic-double-suffix\" "
                + "client_secret='prefix\\'synthetic-single-suffix' "
                + "accessToken=synthetic-camel access_token=synthetic-snake "
                + "access-token=synthetic-kebab "
                + "https://example.test/run?accessToken=synthetic-query-camel"
                + "&access_token=synthetic-query-snake&access-token=synthetic-query-kebab"
                + "&resourceId=42";

        String errorText = sanitizer.sanitizeText(text, 4_096);
        String structuredText = json.readTree(sanitizer.sanitize(Map.of("message", text)))
                .path("message").asText();

        for (String safe : new String[]{errorText, structuredText}) {
            assertFalse(safe.contains("synthetic-"), () -> "credential value leaked: " + safe);
            assertFalse(safe.contains("prefix"));
            assertTrue(safe.contains("resourceId=42"));
        }
    }

    @Test
    void sensitiveKeyMatchingSupportsWordVariantsWithoutRedactingResourceId() throws Exception {
        ObjectMapper json = new ObjectMapper();
        TraceDetailSanitizer sanitizer = new TraceDetailSanitizer(json, 4, 4_096);

        String value = sanitizer.sanitize(Map.ofEntries(
                Map.entry("password", "secret-password"),
                Map.entry("passwd", "secret-passwd"),
                Map.entry("secret", "secret-direct"),
                Map.entry("credential", "secret-credential"),
                Map.entry("Cookie", "secret-cookie"),
                Map.entry("scriptSource", "secret-source"),
                Map.entry("accessToken", "secret-token"),
                Map.entry("apiKey", "secret-api"),
                Map.entry("api_key", "secret-api-snake"),
                Map.entry("access-key", "secret-access-key"),
                Map.entry("private_key", "secret-private-key"),
                Map.entry("client-secret", "secret-client"),
                Map.entry("clientsecret", "secret-client-compact"),
                Map.entry("resourceId", "resource-42")));
        var node = json.readTree(value);

        for (String key : new String[]{
                "password", "passwd", "secret", "credential", "Cookie", "scriptSource",
                "accessToken", "apiKey", "api_key", "access-key", "private_key",
                "client-secret", "clientsecret"}) {
            assertEquals("[REDACTED]", node.path(key).asText(),
                    () -> "sensitive key was not redacted: " + key);
        }
        assertEquals("resource-42", node.path("resourceId").asText());
    }

    @Test
    void redactsSensitiveKeysAndBoundsUtf8Output() {
        TraceDetailSanitizer sanitizer = new TraceDetailSanitizer(new ObjectMapper(), 3, 48);

        String value = sanitizer.sanitize(Map.of(
                "secret", "secret-value",
                "nested", Map.of("token", "token-value", "message", "abcdefghijklmnop")));

        assertFalse(value.contains("secret-value"));
        assertFalse(value.contains("token-value"));
        assertTrue(value.getBytes(StandardCharsets.UTF_8).length <= 48);
    }

    @Test
    void preservesScriptIdentityButRedactsSourceAndExceptionDetails() throws Exception {
        ObjectMapper json = new ObjectMapper();
        TraceDetailSanitizer sanitizer = new TraceDetailSanitizer(json, 4, 1_024);

        String value = sanitizer.sanitize(Map.of(
                "scriptCode", "risk-score",
                "scriptSource", "return secret",
                "exceptionClass", "java.lang.IllegalStateException",
                "stackTrace", "at com.example.Worker.run(Worker.java:10)"));
        var node = json.readTree(value);

        assertEquals("risk-score", node.path("scriptCode").asText());
        assertEquals("[REDACTED]", node.path("scriptSource").asText());
        assertEquals("[REDACTED]", node.path("exceptionClass").asText());
        assertEquals("[REDACTED]", node.path("stackTrace").asText());
    }

    @Test
    void oversizedDetailRemainsValidJsonWithinTheUtf8Limit() {
        ObjectMapper json = new ObjectMapper();
        TraceDetailSanitizer sanitizer = new TraceDetailSanitizer(json, 4, 48);

        String value = sanitizer.sanitize(Map.of("message", "中".repeat(100)));

        assertDoesNotThrow(() -> json.readTree(value));
        assertTrue(value.getBytes(StandardCharsets.UTF_8).length <= 48);
    }

    @Test
    void errorTextDropsStackLinesAndHonorsVerySmallByteLimits() {
        TraceDetailSanitizer sanitizer = new TraceDetailSanitizer(new ObjectMapper());

        String value = sanitizer.sanitizeText(
                "request failed password=secret\njava.lang.IllegalStateException\n\tat worker.run", 8);

        assertFalse(value.contains("secret"));
        assertFalse(value.contains("IllegalStateException"));
        assertTrue(value.getBytes(StandardCharsets.UTF_8).length <= 8);
    }

    @Test
    void structuredStringsRemoveExceptionAndStackWithoutDroppingOrdinaryLinesOrErrorCodes()
            throws Exception {
        ObjectMapper json = new ObjectMapper();
        TraceDetailSanitizer sanitizer = new TraceDetailSanitizer(json, 4, 2_048);

        String value = sanitizer.sanitize(Map.of(
                "message", "YC-RUNTIME-42 java.lang.IllegalStateException: failed\n"
                        + "\tat com.example.Worker.run(Worker.java:10)\n"
                        + "\tat java.base/java.util.Objects.requireNonNull(Objects.java:209)\n"
                        + "\tat app/orders.module@1.0/com.example.LoaderWorker.run(LoaderWorker.java:11)\n"
                        + "ordinary follow-up",
                "value", "ordinary first line\nordinary second line"));
        var node = json.readTree(value);

        assertTrue(node.path("message").asText().contains("YC-RUNTIME-42"));
        assertTrue(node.path("message").asText().contains("failed"));
        assertTrue(node.path("message").asText().contains("ordinary follow-up"));
        assertFalse(node.path("message").asText().contains("IllegalStateException"));
        assertFalse(node.path("message").asText().contains("Worker.java:10"));
        assertFalse(node.path("message").asText().contains("Objects.java"));
        assertFalse(node.path("message").asText().contains("LoaderWorker.java"));
        assertEquals("ordinary first line\nordinary second line", node.path("value").asText());
    }
}
