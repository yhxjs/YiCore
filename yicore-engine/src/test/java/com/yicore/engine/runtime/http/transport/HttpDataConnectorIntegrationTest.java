/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.http.transport;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.yicore.engine.dataaccess.*;
import com.yicore.engine.datasource.HttpDataSourceHandler;
import okhttp3.OkHttpClient;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import static com.yicore.engine.dataaccess.DataAccessModels.ConnectorType.HTTP;
import static org.junit.jupiter.api.Assertions.*;

class HttpDataConnectorIntegrationTest {
    private HttpServer server;
    private HttpDataConnector connector;
    private ConnectionSnapshot connection;
    private final AtomicReference<String> uri = new AtomicReference<>(), body = new AtomicReference<>(), authorization = new AtomicReference<>();
    @BeforeEach void setup() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            uri.set(exchange.getRequestURI().toString()); body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)); authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            if (exchange.getRequestURI().getPath().equals("/slow")) try { Thread.sleep(400); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
            String text = "{\"result\":{\"name\":\"Ada\"}}";
            if (exchange.getRequestURI().getPath().equals("/pages")) text = exchange.getRequestURI().getQuery() == null
                    ? "{\"items\":[{\"id\":1}],\"next\":\"two\"}" : "{\"items\":[{\"id\":2}],\"next\":null}";
            byte[] response = (exchange.getRequestURI().getPath().equals("/large") ? "x".repeat(2048) : text).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, response.length); try (var out = exchange.getResponseBody()) { out.write(response); }
        });
        server.start();
        // Localhost exception belongs to this test transport only, never the production policy.
        var policy = new HttpOutboundUrlPolicy(InetAddress::getAllByName, (scheme, port) -> true, address -> false);
        var transport = new OkHttpOutboundHttpTransport(1024, policy, OkHttpClient.Builder::new);
        var json = new ObjectMapper(); connector = new HttpDataConnector(new HttpDataSourceHandler(json, transport), json);
        connection = new ConnectionSnapshot(1, 1, HTTP, Map.of("baseUrl", "http://127.0.0.1:" + server.getAddress().getPort(), "headers", Map.of("Authorization", "Bearer private-key")));
    }
    @AfterEach void close() { server.stop(0); }
    @Test void retriesTransientActionsOnlyWithAStableExternalIdempotencyKey() {
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var effects = new HashSet<String>(); var keys = new ArrayList<String>();
        server.createContext("/action", exchange -> {
            String key = exchange.getRequestHeaders().getFirst("Idempotency-Key"); keys.add(key); effects.add(key);
            exchange.getRequestBody().readAllBytes();
            byte[] response = "{\"accepted\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(calls.incrementAndGet() == 1 ? 503 : 200, response.length);
            try (var out = exchange.getResponseBody()) { out.write(response); }
        });
        var definition = Map.<String, Object>of("path", "/action", "method", "POST", "maxRetries", 2, "retryIntervalMs", 10,
                "idempotency", Map.of("header", "Idempotency-Key", "inputField", "requestId"));
        assertEquals(Map.of("accepted", true), connector.fetch(connection, definition, Map.of("requestId", "order-42"), 1000));
        assertEquals(List.of("order-42", "order-42"), keys); assertEquals(1, effects.size()); assertEquals(2, calls.get());
        assertThrows(RuntimeException.class, () -> connector.validateOperation(Map.of("path", "/action", "method", "POST", "maxRetries", 1)));
        assertThrows(RuntimeException.class, () -> connector.fetch(connection, definition, Map.of("requestId", "bad\r\nheader"), 1000));
        assertEquals(2, calls.get());
    }
    @Test void doesNotRetryPermanentFailuresOrNonIdempotentPostAndHonorsTheTotalBudget() {
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        server.createContext("/failure", exchange -> {
            calls.incrementAndGet(); exchange.getRequestBody().readAllBytes();
            byte[] response = "{}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(exchange.getRequestURI().getQuery() == null ? 503 : 400, response.length);
            try (var out = exchange.getResponseBody()) { out.write(response); }
        });
        assertThrows(RuntimeException.class, () -> connector.fetch(connection, Map.of("path", "/failure", "method", "POST"), Map.of(), 1000));
        assertEquals(1, calls.get());
        assertThrows(RuntimeException.class, () -> connector.fetch(connection, Map.of("path", "/failure", "maxRetries", 2, "query", Map.of("error", "error")), Map.of("error", "bad"), 1000));
        assertEquals(2, calls.get());
        assertThrows(RuntimeException.class, () -> connector.fetch(connection, Map.of("path", "/failure", "maxRetries", 2, "retryIntervalMs", 1000), Map.of(), 500));
        assertEquals(3, calls.get());
    }
    @Test void encodesPathAndQueryAndPreservesPostJsonLiterals() {
        var definition = Map.<String, Object>of("path", "/customers/${id}", "query", Map.of("q", "search"), "responsePath", "result");
        connector.validateOperation(definition);
        assertEquals(Map.of("name", "Ada"), connector.fetch(connection, definition, Map.of("id", "A/B?x=1", "search", "雪 &+"), 1000));
        assertEquals("/customers/A%2FB%3Fx%3D1?q=%E9%9B%AA%20%26%2B", uri.get()); assertEquals("Bearer private-key", authorization.get());
        connector.fetch(connection, Map.of("path", "/search", "method", "POST"), Map.of("text", "${input.secret}", "nested", Map.of("quote", "\"")), 1000);
        assertTrue(body.get().contains("${input.secret}"));
    }
    @Test void enforcesResponseBudgetTimeoutAndFixedOrigin() {
        assertThrows(RuntimeException.class, () -> connector.fetch(connection, Map.of("path", "/large"), Map.of(), 1000));
        assertThrows(RuntimeException.class, () -> connector.fetch(connection, Map.of("path", "/slow", "timeoutMs", 40), Map.of(), 40));
        assertThrows(RuntimeException.class, () -> connector.validateOperation(Map.of("path", "//other.example/data")));
        assertThrows(RuntimeException.class, () -> connector.validateConnection(Map.of("baseUrl", "https://" + "user:" + UUID.randomUUID() + "@example.com"), null));
        var production = new HttpDataConnector(new HttpDataSourceHandler(new ObjectMapper(), new OkHttpOutboundHttpTransport(1024)), new ObjectMapper());
        assertThrows(RuntimeException.class, () -> production.fetch(connection, Map.of("path", "/"), Map.of(), 1000));
    }
    @ParameterizedTest
    @ValueSource(strings = {"GET", "POST"})
    void transportCannotSpendAnUnconfiguredRetry(String method) {
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        server.createContext("/retry-after", exchange -> {
            exchange.getRequestBody().readAllBytes();
            int attempt = calls.incrementAndGet();
            exchange.getResponseHeaders().set("Retry-After", "0");
            byte[] response = "{}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(attempt == 1 ? 503 : 200, response.length);
            try (var out = exchange.getResponseBody()) { out.write(response); }
        });
        assertThrows(RuntimeException.class, () -> connector.fetch(connection,
                Map.of("path", "/retry-after", "method", method, "maxRetries", 0), Map.of(), 1000));
        assertEquals(1, calls.get());
    }
    @Test void explicitRetryBudgetIncludesResponsesAskingForImmediateRetry() {
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var keys = new ArrayList<String>();
        server.createContext("/retry-budget", exchange -> {
            exchange.getRequestBody().readAllBytes();
            calls.incrementAndGet(); keys.add(exchange.getRequestHeaders().getFirst("Idempotency-Key"));
            exchange.getResponseHeaders().set("Retry-After", "0");
            exchange.sendResponseHeaders(503, -1); exchange.close();
        });
        var definition = Map.<String, Object>of("path", "/retry-budget", "method", "POST", "maxRetries", 1,
                "retryIntervalMs", 10, "idempotency", Map.of("header", "Idempotency-Key", "inputField", "requestId"));
        assertThrows(RuntimeException.class, () -> connector.fetch(connection, definition, Map.of("requestId", "order-42"), 1000));
        assertEquals(2, calls.get()); assertEquals(List.of("order-42", "order-42"), keys);
    }
    @ParameterizedTest
    @ValueSource(strings = {"/%2e%2e/admin", "/.%2E/admin", "/%2E./admin", "/%252e%252e/admin",
            "/x/%2e%2e/%2e%2e/admin", "/%2e%2e%2fadmin", "/%2e%2e%5cadmin", "/%2e%2e;ignored/admin"})
    void rejectsEncodedParentPathsBeforeSendingCredentials(String path) {
        var scoped = new ConnectionSnapshot(1, 1, HTTP, Map.of("baseUrl", "http://127.0.0.1:" + server.getAddress().getPort() + "/allowed/",
                "headers", Map.of("Authorization", "Bearer private-key")));
        assertThrows(RuntimeException.class, () -> connector.fetch(scoped, Map.of("path", path), Map.of(), 1000));
        assertNull(uri.get()); assertNull(authorization.get());
    }
    @ParameterizedTest
    @ValueSource(strings = {"/allowed", "/allowed/", "/allowed%20area/"})
    void keepsOrdinaryRequestsInsideTheConfiguredBaseDirectory(String basePath) {
        var scoped = new ConnectionSnapshot(1, 1, HTTP, Map.of("baseUrl", "http://127.0.0.1:" + server.getAddress().getPort() + basePath,
                "headers", Map.of("Authorization", "Bearer private-key")));
        connector.fetch(scoped, Map.of("path", "/customers/${id}"), Map.of("id", "A/B"), 1000);
        assertEquals(basePath.replaceAll("/+$", "") + "/customers/A%2FB", uri.get());
        assertEquals("Bearer private-key", authorization.get());
    }
    @ParameterizedTest
    @ValueSource(strings = {"..", "../admin", "%2e%2e/admin", "..\\admin", "..;ignored/admin"})
    void rejectsTraversalInsidePathParameter(String value) {
        assertThrows(RuntimeException.class, () -> connector.fetch(connection,
                Map.of("path", "/customers/${id}"), Map.of("id", value), 1000));
        assertNull(uri.get());
    }
    @Test void cursorPaginationCollectsAllPagesAndRejectsIncompleteResultsAtLimits() {
        var definition = new LinkedHashMap<String, Object>(Map.of("path", "/pages", "responsePath", "items", "pagination",
                Map.of("cursorParameter", "cursor", "nextCursorPath", "next", "maxPages", 2, "maxRecords", 2)));
        assertEquals(List.of(Map.of("id", 1), Map.of("id", 2)), connector.fetch(connection, definition, Map.of(), 1000));
        definition.put("pagination", Map.of("cursorParameter", "cursor", "nextCursorPath", "next", "maxPages", 1));
        assertThrows(RuntimeException.class, () -> connector.fetch(connection, definition, Map.of(), 1000));
        definition.put("pagination", Map.of("cursorParameter", "cursor", "nextCursorPath", "next", "maxPages", 2, "maxRecords", 1));
        assertThrows(RuntimeException.class, () -> connector.fetch(connection, definition, Map.of(), 1000));
    }
}
