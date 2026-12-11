/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.gateway;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.yicore.api.action.*;
import com.yicore.api.gateway.GatewayActionContract;
import com.yicore.api.gateway.GatewaySignatures;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.*;

import static com.yicore.api.gateway.GatewayProtocol.*;
import static org.junit.jupiter.api.Assertions.*;

class GatewayClientTest {
    @ActionSubject(code = "contract", name = "Contract", type = "TEST")
    public static class Actions {
        final AtomicInteger calls = new AtomicInteger();
        @ActionMethod(code = "send", name = "Send")
        public int send(@ActionParam(name = "id", label = "ID", type = "string") String id) { return calls.incrementAndGet(); }
    }

    @Test void replacedEndpointRejectsOldOrMissingContractBeforeBusinessInvocation() throws Exception {
        int port;
        try (var socket = new ServerSocket(0, 0, InetAddress.getLoopbackAddress())) { port = socket.getLocalPort(); }
        byte[] bytes = new byte[32]; new java.security.SecureRandom().nextBytes(bytes);
        var config = new GatewayClient.Config("http://127.0.0.1:1", "contract", "one", "http://127.0.0.1:" + port + "/rpc",
                "127.0.0.1", port, "contract-test-key", Base64.getUrlEncoder().withoutPadding().encodeToString(bytes), GatewayClient.Config.DEFAULT_NONCE_CAPACITY);
        var actions = new Actions(); var json = new ObjectMapper();
        try (var gateway = new GatewayClient(config, actions); var http = HttpClient.newHttpClient()) {
            gateway.start();
            var old = new Action("send", "Send", "", false, List.of(new Param("id", "ID", "number", false, List.of(), "", "")));
            String current = GatewayActionContract.hash(gateway.actions().getFirst());
            for (String contract : Arrays.asList(null, GatewayActionContract.hash(old), current)) {
                var payload = new LinkedHashMap<String, Object>();
                payload.put("actionCode", "send"); payload.put("params", Map.of("id", "7"));
                if (contract != null) payload.put("actionContractHash", contract);
                String nonce = UUID.randomUUID().toString(), timestamp = Long.toString(System.currentTimeMillis());
                byte[] body = json.writeValueAsBytes(new Request(VERSION, nonce, "INVOKE", "contract", "one", payload));
                var request = HttpRequest.newBuilder(URI.create(config.endpoint())).timeout(Duration.ofSeconds(5))
                        .header(KEY, config.accessKey()).header(TIME, timestamp).header(NONCE, nonce)
                        .header(SIGNATURE, GatewaySignatures.sign(config.secret(), "REQUEST", config.accessKey(), timestamp, nonce, body))
                        .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
                var response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
                assertTrue(GatewaySignatures.verify(config.secret(), "RESPONSE", config.accessKey(), timestamp, nonce,
                        response.body(), response.headers().firstValue(SIGNATURE).orElse(null)));
                boolean valid = current.equals(contract);
                assertEquals(valid ? 200 : 409, response.statusCode());
                assertEquals(valid ? "OK" : "CONTRACT_MISMATCH", json.readTree(response.body()).path("code").asText());
                assertEquals(valid ? 1 : 0, actions.calls.get());
            }
        }
    }
    private static final String SENSITIVE = "private-provider-credential-do-not-log";

    @ActionSubject(code = "diagnostics", name = "Diagnostics", type = "TEST")
    public static class DiagnosticActions {
        @ActionMethod(code = "fail", name = "Fail")
        public String fail() { throw new IllegalStateException(SENSITIVE); }

        @ActionMethod(code = "encoding", name = "Encoding")
        public BrokenResult encoding() { return new BrokenResult(); }
    }

    public static class BrokenResult {
        public String getValue() { throw new IllegalArgumentException(SENSITIVE); }
    }

    @Test
    void failuresAreCorrelatedLocallyWithoutLeakingValuesOrThrowableMessages() throws Exception {
        var records = new CopyOnWriteArrayList<LogRecord>();
        Handler capture = new Handler() {
            @Override public void publish(LogRecord record) { records.add(record); }
            @Override public void flush() { }
            @Override public void close() { }
        };
        Logger logger = Logger.getLogger(GatewayClient.class.getName());
        Level previous = logger.getLevel();
        logger.setLevel(Level.ALL); logger.addHandler(capture);
        byte[] random = new byte[32]; new SecureRandom().nextBytes(random);
        String secret = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        int port;
        try (var free = new ServerSocket(0, 0, InetAddress.getLoopbackAddress())) { port = free.getLocalPort(); }
        var config = new GatewayClient.Config("http://127.0.0.1:1", "diagnostics", "one",
                "http://127.0.0.1:" + port + "/rpc", "127.0.0.1", port, "diagnostic-key", secret, GatewayClient.Config.DEFAULT_NONCE_CAPACITY);
        try (var gateway = new GatewayClient(config, new DiagnosticActions()); var client = HttpClient.newHttpClient()) {
            gateway.start();
            var json = new ObjectMapper();
            for (String action : new String[] { "fail", "encoding" }) {
                String nonce = UUID.randomUUID().toString(), time = Long.toString(System.currentTimeMillis());
                byte[] body = json.writeValueAsBytes(new Request(VERSION, nonce, "INVOKE", "diagnostics", "one",
                        Map.of("actionCode", action, "actionContractHash", GatewayActionContract.hash(gateway.actions().stream().filter(a -> a.code().equals(action)).findFirst().orElseThrow()), "params", Map.of("unrelated", SENSITIVE))));
                var request = HttpRequest.newBuilder(URI.create(config.endpoint())).timeout(Duration.ofSeconds(3))
                        .header(KEY, config.accessKey()).header(TIME, time).header(NONCE, nonce)
                        .header(SIGNATURE, GatewaySignatures.sign(secret, "REQUEST", config.accessKey(), time, nonce, body))
                        .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
                var response = client.send(request, HttpResponse.BodyHandlers.ofString());
                assertEquals(action.equals("fail") ? 200 : 500, response.statusCode());
                assertFalse(response.body().contains(SENSITIVE));
                assertFalse(response.body().contains(secret));
                String expectedCode = action.equals("fail") ? "ACTION_FAILED" : "INVALID_RESULT";
                assertEquals(expectedCode, json.readTree(response.body()).path("code").asText());
                var diagnostic = records.stream().filter(r -> r.getMessage().contains(nonce)).findFirst()
                        .orElseThrow(() -> new AssertionError("Missing local diagnostic for " + action));
                assertTrue(diagnostic.getMessage().contains("action=" + action));
                assertTrue(diagnostic.getMessage().contains("failureType="));
                assertTrue(diagnostic.getMessage().contains("frames="));
                assertTrue(diagnostic.getMessage().contains("IllegalStateException")
                        || diagnostic.getMessage().contains("IllegalArgumentException"));
                assertNull(diagnostic.getThrown(), "Logging a Throwable would leak its original message");
            }
            assertTrue(records.stream().noneMatch(r -> r.getMessage().contains(SENSITIVE) || r.getMessage().contains(secret)));
        } finally {
            logger.removeHandler(capture); logger.setLevel(previous);
        }
    }

    @ActionSubject(code = "nonce", name = "Nonce", type = "TEST")
    public static class NonceActions {
        final AtomicInteger calls = new AtomicInteger();
        @ActionMethod(code = "ping", name = "Ping") public int ping() { return calls.incrementAndGet(); }
    }

    @Test void validatesCapacity() {
        var config = new GatewayClient.Config("", "nonce", "one", "", "", 0, "", "", GatewayClient.Config.DEFAULT_NONCE_CAPACITY);
        assertEquals(100_000, config.nonceCapacity());
        for (int invalid : new int[] { -1, 0, GatewayClient.Config.MAX_NONCE_CAPACITY + 1 })
            assertThrows(IllegalArgumentException.class,
                    () -> new GatewayClient.Config("", "nonce", "one", "", "", 0, "", "", invalid));
        assertEquals(1, new GatewayClient.Config("", "nonce", "one", "", "", 0, "", "", 1).nonceCapacity());
        assertEquals(GatewayClient.Config.MAX_NONCE_CAPACITY,
                new GatewayClient.Config("", "nonce", "one", "", "", 0, "", "", GatewayClient.Config.MAX_NONCE_CAPACITY).nonceCapacity());
    }

    @Test void signedCapacityErrorIsDistinctAndNeverExecutesOrEvictsAnAction() throws Exception {
        byte[] random = new byte[32]; new SecureRandom().nextBytes(random);
        String secret = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        int port;
        try (var socket = new ServerSocket(0, 0, InetAddress.getLoopbackAddress())) { port = socket.getLocalPort(); }
        var config = new GatewayClient.Config("http://127.0.0.1:1", "nonce", "one",
                "http://127.0.0.1:" + port + "/rpc", "127.0.0.1", port, "nonce-test-key", secret, 1);
        var actions = new NonceActions();
        try (var gateway = new GatewayClient(config, actions); var http = HttpClient.newHttpClient()) {
            gateway.start();
            var json = new ObjectMapper();
            String firstNonce = UUID.randomUUID().toString();
            String time = Long.toString(System.currentTimeMillis() + 299_000);
            // Unauthenticated attempts must not consume the single available slot.
            var invalid = http.send(request(config, firstNonce, time, false), HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(401, invalid.statusCode());
            assertEquals(0, actions.calls.get());
            var accepted = send(http, config, firstNonce, time);
            assertEquals(200, accepted.statusCode());
            assertEquals("OK", json.readTree(accepted.body()).path("code").asText());
            var full = send(http, config, UUID.randomUUID().toString(), time);
            assertEquals(503, full.statusCode());
            assertEquals("NONCE_CAPACITY_EXCEEDED", json.readTree(full.body()).path("code").asText());
            var replay = send(http, config, firstNonce, time);
            assertEquals(409, replay.statusCode());
            assertEquals("REPLAY", json.readTree(replay.body()).path("code").asText());
            assertEquals(1, actions.calls.get());
        }
    }

    private static HttpResponse<byte[]> send(HttpClient client, GatewayClient.Config config, String nonce, String time) throws Exception {
        var response = client.send(request(config, nonce, time, true), HttpResponse.BodyHandlers.ofByteArray());
        assertTrue(GatewaySignatures.verify(config.secret(), "RESPONSE", config.accessKey(), time, nonce,
                response.body(), response.headers().firstValue(SIGNATURE).orElse(null)));
        return response;
    }

    private static HttpRequest request(GatewayClient.Config config, String nonce, String time, boolean valid) throws Exception {
        byte[] body = new ObjectMapper().writeValueAsBytes(new Request(VERSION, nonce, "INVOKE", "nonce", "one",
                Map.of("actionCode", "ping", "actionContractHash", GatewayActionContract.hash(new Action("ping", "Ping", "", false, java.util.List.of())), "params", Map.of())));
        return HttpRequest.newBuilder(URI.create(config.endpoint())).timeout(Duration.ofSeconds(5))
                .header(KEY, config.accessKey()).header(TIME, time).header(NONCE, nonce)
                .header(SIGNATURE, valid ? GatewaySignatures.sign(config.secret(), "REQUEST", config.accessKey(), time, nonce, body) : "invalid")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
    }

    @ActionSubject(code = "audit", name = "Audit", type = "TEST")
    public static class TimeoutActions {
        @ActionMethod(code = "ping", name = "Ping")
        public String ping() { return "pong"; }
        @ActionMethod(code = "slow", name = "Slow")
        public String slow() throws InterruptedException { Thread.sleep(5500); return "completed"; }
    }

    @Test
    void rejectsMissingCredentialsBeforeWaitingForTheBody() throws Exception {
        try (var fixture = new Fixture(); var socket = fixture.socket()) {
            socket.setSoTimeout(1500);
            write(socket, "POST /rpc HTTP/1.1\r\nHost: localhost\r\nContent-Length: 1024\r\nConnection: close\r\n\r\n{");
            assertTrue(readHeaders(socket).startsWith("HTTP/1.1 401"));
        }
    }

    @Test
    void partialBodiesAndTrickledHeadersExpireWithoutBlockingValidCalls() throws Exception {
        // An embedding application may initialize the JDK server before this SDK.
        var existing = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        existing.start(); existing.stop(0);
        try (var fixture = new Fixture(); var first = fixture.socket(); var second = fixture.socket(); var header = fixture.socket();
             var drip = Executors.newScheduledThreadPool(1)) {
            for (var socket : List.of(first, second)) {
                socket.setSoTimeout(7000);
                write(socket, fixture.partialRequest(socket == second));
                assertTrue(readHeaders(socket).startsWith("HTTP/1.1 100"));
            }
            header.setSoTimeout(7000);
            write(header, "POST /rpc HTTP/1.1\r\nHost: localhost\r\nX-Slow: ");
            drip.scheduleAtFixedRate(() -> {
                try { write(header, "a"); write(first, " "); write(second, " "); }
                catch (IOException closed) { throw new java.io.UncheckedIOException(closed); }
            }, 100, 100, TimeUnit.MILLISECONDS);
            assertEquals("pong", fixture.ping());
            for (var socket : List.of(first, second, header)) assertClosed(socket);
            for (int i = 0; i < 12; i++) assertEquals("pong", fixture.ping());
        }
    }

    @Test
    void completedReadsDoNotApplyTheNetworkDeadlineToBusinessActions() throws Exception {
        try (var fixture = new Fixture()) {
            assertEquals("completed", fixture.call("slow", Duration.ofSeconds(8)));
            assertEquals("pong", fixture.ping());
        }
    }

    private static void assertClosed(Socket socket) throws IOException {
        try { while (socket.getInputStream().read() != -1) { } }
        catch (SocketException closed) { /* A reset also releases the connection. */ }
    }

    private static void write(Socket socket, String value) throws IOException {
        socket.getOutputStream().write(value.getBytes(StandardCharsets.US_ASCII)); socket.getOutputStream().flush();
    }

    private static String readHeaders(Socket socket) throws IOException {
        var bytes = new java.io.ByteArrayOutputStream();
        while (bytes.size() < 8192) {
            int value = socket.getInputStream().read();
            if (value < 0) break;
            bytes.write(value);
            if (bytes.toString(StandardCharsets.US_ASCII).endsWith("\r\n\r\n")) break;
        }
        return bytes.toString(StandardCharsets.US_ASCII);
    }

    private static final class Fixture implements AutoCloseable {
        final String key = "audit-access", secret;
        final int port;
        final GatewayClient gateway;
        final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
        Fixture() throws Exception {
            byte[] random = new byte[32]; new SecureRandom().nextBytes(random);
            secret = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
            try (var free = new ServerSocket(0, 0, InetAddress.getLoopbackAddress())) { port = free.getLocalPort(); }
            gateway = new GatewayClient(new GatewayClient.Config("http://127.0.0.1:1", "audit", "instance", "http://127.0.0.1:" + port + "/rpc", "127.0.0.1", port, key, secret, GatewayClient.Config.DEFAULT_NONCE_CAPACITY), new TimeoutActions());
            gateway.start();
        }
        Socket socket() throws IOException { return new Socket("127.0.0.1", port); }
        String partialRequest(boolean chunked) {
            return "POST /rpc HTTP/1.1\r\nHost: localhost\r\n" + (chunked ? "Transfer-Encoding: chunked" : "Content-Length: 1024") + "\r\nExpect: 100-continue\r\nConnection: close\r\n"
                    + KEY + ": " + key + "\r\n" + TIME + ": " + System.currentTimeMillis() + "\r\n"
                    + NONCE + ": " + UUID.randomUUID() + "\r\n" + SIGNATURE + ": " + "A".repeat(43) + "\r\n\r\n" + (chunked ? "400\r\n{" : "{");
        }
        String ping() throws Exception { return call("ping", Duration.ofMillis(1500)); }
        String call(String action, Duration timeout) throws Exception {
            String nonce = UUID.randomUUID().toString(), time = Long.toString(System.currentTimeMillis());
            var json = new ObjectMapper();
            byte[] body = json.writeValueAsBytes(new Request(VERSION, nonce, "INVOKE", "audit", "instance", Map.of("actionCode", action, "actionContractHash", GatewayActionContract.hash(gateway.actions().stream().filter(a -> a.code().equals(action)).findFirst().orElseThrow()), "params", Map.of())));
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/rpc")).timeout(timeout)
                    .header(KEY, key).header(TIME, time).header(NONCE, nonce)
                    .header(SIGNATURE, GatewaySignatures.sign(secret, "REQUEST", key, time, nonce, body))
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, response.statusCode());
            assertTrue(GatewaySignatures.verify(secret, "RESPONSE", key, time, nonce, response.body(), response.headers().firstValue(SIGNATURE).orElse(null)));
            return json.readTree(response.body()).path("data").asText();
        }
        public void close() { gateway.close(); http.shutdownNow(); }
    }
}
