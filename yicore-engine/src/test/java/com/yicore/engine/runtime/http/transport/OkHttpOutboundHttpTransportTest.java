/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.http.transport;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.sun.net.httpserver.HttpServer;
import com.yicore.engine.observability.OperationalMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import okhttp3.ConnectionPool;
import okhttp3.OkHttpClient;
import okhttp3.tls.HandshakeCertificates;
import okhttp3.tls.HeldCertificate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.io.InterruptedIOException;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OkHttpOutboundHttpTransportTest {

    private static final int RESPONSE_LIMIT = 32;

    private final AtomicInteger redirectTargetHits = new AtomicInteger();
    private final AtomicReference<String> receivedHost = new AtomicReference<>();
    private HttpServer server;
    private int serverPort;

    @BeforeEach
    void setUp() throws Exception {
        byte[] oversized = "x".repeat(RESPONSE_LIMIT + 1)
                .getBytes(StandardCharsets.UTF_8);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/fixed", exchange -> {
            exchange.sendResponseHeaders(200, oversized.length);
            exchange.getResponseBody().write(oversized);
            exchange.close();
        });
        server.createContext("/chunked", exchange -> {
            exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().write(oversized);
            exchange.close();
        });
        server.createContext("/redirect", exchange -> {
            exchange.getResponseHeaders().add(
                    "Location", baseUrl("dns-rebinding.invalid") + "/redirect-target");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/redirect-target", exchange -> {
            redirectTargetHits.incrementAndGet();
            respond(exchange, "ok");
        });
        server.createContext("/bound", exchange -> {
            receivedHost.set(exchange.getRequestHeaders().getFirst("Host"));
            respond(exchange, "ok");
        });
        server.createContext("/private-path", exchange -> respond(exchange, "ok"));
        server.start();
        serverPort = server.getAddress().getPort();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void gatewayRpcDoesNotResendAfterRetryable503() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        server.createContext("/gateway-retry", exchange -> {
            attempts.incrementAndGet(); exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().add("Retry-After", "0");
            exchange.sendResponseHeaders(503, -1); exchange.close();
        });
        String url = baseUrl("127.0.0.1") + "/gateway-retry";
        var policy = testPolicy(loopbackResolver());
        var result = transport(policy).execute(new OutboundHttpTransport.Request(OutboundHttpTransport.Purpose.GATEWAY_RPC,
                url, url, "POST", Map.of("Content-Type", "application/json"), "{}", 1000, 2000,
                OutboundHttpTransport.ResponseMode.BOUNDED_BODY, policy.validateGateway(url, 1000)));
        assertEquals(503, result.status()); assertEquals(1, attempts.get());
    }

    @Test
    void resolvesOnceAndConnectsOnlyToInitiallyValidatedAddress() throws Exception {
        AtomicInteger resolutions = new AtomicInteger();
        HttpOutboundUrlPolicy policy = testPolicy(host -> resolutions.incrementAndGet() == 1
                ? new InetAddress[]{InetAddress.getByName("127.0.0.1")}
                : new InetAddress[]{InetAddress.getByName("203.0.113.9")});

        OutboundHttpTransport.Response response = transport(policy).execute(request(
                baseUrl("dns-rebinding.invalid") + "/bound",
                OutboundHttpTransport.ResponseMode.BOUNDED_BODY));

        assertEquals(200, response.status());
        assertEquals("ok", response.body());
        assertEquals(1, resolutions.get());
        assertEquals("dns-rebinding.invalid:" + serverPort, receivedHost.get());
    }

    @Test
    void rejectsOversizedContentLengthBeforeMaterializingBody() {
        assertThrows(OutboundHttpResponseTooLargeException.class,
                () -> execute("/fixed", OutboundHttpTransport.ResponseMode.BOUNDED_BODY));
    }

    @Test
    void rejectsOversizedChunkedBodyDuringStreamingRead() {
        assertThrows(OutboundHttpResponseTooLargeException.class,
                () -> execute("/chunked", OutboundHttpTransport.ResponseMode.BOUNDED_BODY));
    }

    @Test
    void discardModeNeverMaterializesOversizedBody() throws Exception {
        OutboundHttpTransport.Response response = execute(
                "/fixed", OutboundHttpTransport.ResponseMode.DISCARD_BODY);

        assertEquals(200, response.status());
        assertEquals("", response.body());
    }

    @Test
    void doesNotFollowRedirects() throws Exception {
        OutboundHttpTransport.Response response = execute(
                "/redirect", OutboundHttpTransport.ResponseMode.BOUNDED_BODY);

        assertEquals(302, response.status());
        assertEquals(0, redirectTargetHits.get());
    }

    @Test
    void overridesConfiguredProxyWithNoProxy() throws Exception {
        Proxy unreachableProxy = new Proxy(
                Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", 1));
        Supplier<OkHttpClient.Builder> builders = () ->
                new OkHttpClient.Builder().proxy(unreachableProxy);
        OkHttpOutboundHttpTransport transport = new OkHttpOutboundHttpTransport(
                RESPONSE_LIMIT,
                testPolicy(loopbackResolver()),
                builders);

        OutboundHttpTransport.Response response = transport.execute(request(
                baseUrl("proxy-bypass.invalid") + "/bound",
                OutboundHttpTransport.ResponseMode.BOUNDED_BODY));

        assertEquals(200, response.status());
    }

    @Test
    void enforcesOverallRequestTimeoutWhileTheResponseKeepsProgressing() throws Exception {
        try (MockWebServer slowServer = new MockWebServer()) {
            slowServer.enqueue(new MockResponse.Builder()
                    .code(200)
                    .body("x".repeat(RESPONSE_LIMIT))
                    .throttleBody(1, 50, TimeUnit.MILLISECONDS)
                    .build());
            slowServer.start(InetAddress.getByName("127.0.0.1"), 0);
            HttpOutboundUrlPolicy policy = testPolicy(loopbackResolver());
            String url = "http://slow-target.invalid:" + slowServer.getPort() + "/slow";
            OutboundHttpTransport.Request request = new OutboundHttpTransport.Request(
                    OutboundHttpTransport.Purpose.HTTP_DATA_SOURCE,
                    url,
                    url,
                    "GET",
                    Map.of(),
                    null,
                    1000,
                    200,
                    OutboundHttpTransport.ResponseMode.BOUNDED_BODY);

            assertThrows(InterruptedIOException.class,
                    () -> transport(policy).execute(request));
        }
    }

    @Test
    void dnsResolutionUsesTheSameRequestTimeoutAndNeverConnectsAfterExpiry() throws Exception {
        HttpOutboundUrlPolicy policy = testPolicy(host -> {
            try {
                Thread.sleep(250);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            return new InetAddress[]{InetAddress.getByName("127.0.0.1")};
        });
        String url = baseUrl("slow-dns.invalid") + "/bound";
        OutboundHttpTransport.Request request = new OutboundHttpTransport.Request(
                OutboundHttpTransport.Purpose.HTTP_DATA_SOURCE,
                url, url, "GET", Map.of(), null, 1000, 50,
                OutboundHttpTransport.ResponseMode.BOUNDED_BODY);

        assertThrows(InterruptedIOException.class, () -> transport(policy).execute(request));
        assertEquals(null, receivedHost.get());
    }

    @Test
    void keepsTlsSniAndCertificateIdentityOnOriginalHost() throws Exception {
        HeldCertificate certificate = new HeldCertificate.Builder()
                .commonName("pinned.test")
                .addSubjectAlternativeName("pinned.test")
                .build();
        HandshakeCertificates serverCertificates = new HandshakeCertificates.Builder()
                .heldCertificate(certificate)
                .build();
        HandshakeCertificates clientCertificates = new HandshakeCertificates.Builder()
                .addTrustedCertificate(certificate.certificate())
                .build();

        try (MockWebServer tlsServer = new MockWebServer()) {
            tlsServer.useHttps(serverCertificates.sslSocketFactory());
            tlsServer.enqueue(new MockResponse.Builder().code(200).body("secure").build());
            tlsServer.start(InetAddress.getByName("127.0.0.1"), 0);
            HttpOutboundUrlPolicy policy = testPolicy(host ->
                    new InetAddress[]{InetAddress.getByName("127.0.0.1")});
            OkHttpOutboundHttpTransport transport = new OkHttpOutboundHttpTransport(
                    RESPONSE_LIMIT,
                    policy,
                    () -> new OkHttpClient.Builder().sslSocketFactory(
                            clientCertificates.sslSocketFactory(),
                            clientCertificates.trustManager()));

            OutboundHttpTransport.Response response = transport.execute(request(
                    "https://pinned.test:" + tlsServer.getPort() + "/tls",
                    OutboundHttpTransport.ResponseMode.BOUNDED_BODY));

            assertEquals(200, response.status());
            assertEquals("secure", response.body());
            assertTrue(tlsServer.takeRequest(1, TimeUnit.SECONDS)
                    .getHandshakeServerNames().contains("pinned.test"));
        }
    }

    @Test
    void reusesTlsConnectionAcrossBudgetsOnlyAfterRevalidatingTheAddress() throws Exception {
        HeldCertificate certificate = new HeldCertificate.Builder()
                .commonName("pinned.test")
                .addSubjectAlternativeName("pinned.test")
                .build();
        HandshakeCertificates serverCertificates = new HandshakeCertificates.Builder()
                .heldCertificate(certificate).build();
        HandshakeCertificates clientCertificates = new HandshakeCertificates.Builder()
                .addTrustedCertificate(certificate.certificate()).build();

        try (MockWebServer tlsServer = new MockWebServer()) {
            tlsServer.useHttps(serverCertificates.sslSocketFactory());
            tlsServer.enqueue(new MockResponse.Builder().code(200).body("one").build());
            tlsServer.enqueue(new MockResponse.Builder().code(200).body("two").build());
            tlsServer.enqueue(new MockResponse.Builder().code(200).body("three").build());
            tlsServer.start(InetAddress.getByName("127.0.0.1"), 0);
            AtomicInteger validations = new AtomicInteger();
            AtomicInteger builders = new AtomicInteger();
            HttpOutboundUrlPolicy policy = testPolicy(host -> {
                validations.incrementAndGet();
                return new InetAddress[]{InetAddress.getByName("127.0.0.1")};
            });
            OkHttpOutboundHttpTransport transport = new OkHttpOutboundHttpTransport(
                    RESPONSE_LIMIT, policy, () -> {
                builders.incrementAndGet();
                return new OkHttpClient.Builder().sslSocketFactory(
                        clientCertificates.sslSocketFactory(), clientCertificates.trustManager());
            });
            String url = "https://pinned.test:" + tlsServer.getPort() + "/tls";
            assertEquals("one", transport.execute(request(url, 1500, 3000)).body());
            assertEquals("two", transport.execute(request(url, 2500, 4000)).body());
            assertEquals("three", transport.execute(request(url, 1500, 3000)).body());
            int firstConnection = tlsServer.takeRequest(1, TimeUnit.SECONDS).getConnectionIndex();
            assertEquals(firstConnection,
                    tlsServer.takeRequest(1, TimeUnit.SECONDS).getConnectionIndex());
            assertEquals(firstConnection,
                    tlsServer.takeRequest(1, TimeUnit.SECONDS).getConnectionIndex());
            assertEquals(3, validations.get());
            assertEquals(1, builders.get());
        }
    }

    @Test
    void reusedPoolAppliesEachRequestsConnectReadWriteAndOverallTimeouts() throws Exception {
        try (MockWebServer slowServer = new MockWebServer()) {
            slowServer.enqueue(new MockResponse.Builder().code(200).body("warm").build());
            slowServer.enqueue(new MockResponse.Builder().code(200).body("longer budget")
                    .bodyDelay(750, TimeUnit.MILLISECONDS).build());
            slowServer.enqueue(new MockResponse.Builder().code(200)
                    .body("x".repeat(RESPONSE_LIMIT))
                    .throttleBody(1, 50, TimeUnit.MILLISECONDS).build());
            slowServer.start(InetAddress.getByName("127.0.0.1"), 0);
            List<List<Integer>> observedTimeouts = new ArrayList<>();
            OkHttpOutboundHttpTransport transport = new OkHttpOutboundHttpTransport(
                    RESPONSE_LIMIT, testPolicy(loopbackResolver()),
                    () -> new OkHttpClient.Builder().addNetworkInterceptor(chain -> {
                        observedTimeouts.add(List.of(chain.connectTimeoutMillis(),
                                chain.readTimeoutMillis(), chain.writeTimeoutMillis()));
                        return chain.proceed(chain.request());
                    }));
            String url = "http://budgets.test:" + slowServer.getPort() + "/";

            assertEquals("warm", transport.execute(request(url, 250, 500)).body());
            assertEquals("longer budget", transport.execute(request(url, 1000, 1500)).body());
            assertThrows(InterruptedIOException.class,
                    () -> transport.execute(request(url, 75, 200)));
            assertEquals(List.of(List.of(250, 500, 500), List.of(1000, 1500, 1500),
                    List.of(75, 200, 200)), observedTimeouts);
            int connection = slowServer.takeRequest(1, TimeUnit.SECONDS).getConnectionIndex();
            assertEquals(connection,
                    slowServer.takeRequest(1, TimeUnit.SECONDS).getConnectionIndex());
            assertEquals(connection,
                    slowServer.takeRequest(1, TimeUnit.SECONDS).getConnectionIndex());
            transport.close();
        }
    }

    @Test
    void changedValidatedAddressSetDoesNotReuseTheStillAllowedOldConnection() throws Exception {
        try (MockWebServer destination = new MockWebServer()) {
            destination.enqueue(new MockResponse.Builder().code(200).body("one").build());
            destination.enqueue(new MockResponse.Builder().code(200).body("two").build());
            destination.start(InetAddress.getByName("127.0.0.1"), 0);
            AtomicInteger validations = new AtomicInteger();
            HttpOutboundUrlPolicy policy = testPolicy(host -> validations.incrementAndGet() == 1
                    ? new InetAddress[]{InetAddress.getByName("127.0.0.1")}
                    : new InetAddress[]{InetAddress.getByName("127.0.0.1"),
                            InetAddress.getByName("127.0.0.2")});
            OkHttpOutboundHttpTransport transport = transport(policy);
            OutboundHttpTransport.Request request = request(
                    "http://changed-set.test:" + destination.getPort() + "/",
                    OutboundHttpTransport.ResponseMode.BOUNDED_BODY);

            assertEquals("one", transport.execute(request).body());
            assertEquals("two", transport.execute(request).body());
            int firstConnection = destination.takeRequest(1, TimeUnit.SECONDS).getConnectionIndex();
            assertTrue(firstConnection != destination.takeRequest(1, TimeUnit.SECONDS)
                    .getConnectionIndex());
            assertEquals(2, validations.get());
            transport.close();
        }
    }

    @Test
    void rejectsARevalidatedAddressBeforeReusingAPooledConnection() throws Exception {
        AtomicInteger validations = new AtomicInteger();
        HttpOutboundUrlPolicy policy = new HttpOutboundUrlPolicy(
                host -> new InetAddress[]{InetAddress.getByName(validations.incrementAndGet() == 1
                        ? "127.0.0.1" : "127.0.0.2")},
                (scheme, port) -> true,
                address -> !address.getHostAddress().equals("127.0.0.1"));
        OkHttpOutboundHttpTransport transport = transport(policy);
        OutboundHttpTransport.Request request = request(baseUrl("newly-rejected.test") + "/bound",
                OutboundHttpTransport.ResponseMode.BOUNDED_BODY);

        assertEquals("ok", transport.execute(request).body());
        assertThrows(OutboundHttpTargetRejectedException.class, () -> transport.execute(request));
        assertEquals(2, validations.get());
        transport.close();
    }

    @Test
    void evictsTheOldestTargetPoolAndClosesAllCachedIdleConnections() throws Exception {
        List<ConnectionPool> pools = new ArrayList<>();
        OkHttpOutboundHttpTransport transport = new OkHttpOutboundHttpTransport(
                RESPONSE_LIMIT, testPolicy(loopbackResolver()), () -> {
                    ConnectionPool pool = new ConnectionPool();
                    pools.add(pool);
                    return new OkHttpClient.Builder().connectionPool(pool);
                });
        try {
            for (int index = 0; index < 65; index++) {
                assertEquals("ok", transport.execute(request(
                        baseUrl("pool-" + index + ".test") + "/bound",
                        OutboundHttpTransport.ResponseMode.BOUNDED_BODY)).body());
            }
            assertEquals(65, pools.size());
            assertEquals(0, pools.getFirst().connectionCount());
            assertEquals(1, pools.getLast().idleConnectionCount());
            transport.execute(request(baseUrl("pool-0.test") + "/bound",
                    OutboundHttpTransport.ResponseMode.BOUNDED_BODY));
            assertEquals(66, pools.size());
        } finally {
            transport.close();
        }
        assertTrue(pools.stream().allMatch(pool -> pool.connectionCount() == 0));
    }

    @Test
    void changedValidatedAddressNeverReusesAnOldConnection() throws Exception {
        try (MockWebServer destination = new MockWebServer()) {
            destination.enqueue(new MockResponse.Builder().code(200).body("first").build());
            destination.start(InetAddress.getByName("127.0.0.1"), 0);
            AtomicInteger validations = new AtomicInteger();
            AtomicInteger builders = new AtomicInteger();
            HttpOutboundUrlPolicy policy = testPolicy(host -> new InetAddress[]{
                    InetAddress.getByName(validations.incrementAndGet() == 1
                            ? "127.0.0.1" : "127.0.0.2")});
            OkHttpOutboundHttpTransport transport = new OkHttpOutboundHttpTransport(
                    RESPONSE_LIMIT, policy, () -> {
                builders.incrementAndGet();
                return new OkHttpClient.Builder();
            });
            OutboundHttpTransport.Request request = request(
                    "http://revalidated.test:" + destination.getPort() + "/",
                    OutboundHttpTransport.ResponseMode.BOUNDED_BODY);

            assertEquals("first", transport.execute(request).body());
            assertThrows(IOException.class, () -> transport.execute(request));
            assertEquals(1, destination.getRequestCount());
            assertEquals(2, validations.get());
            assertEquals(2, builders.get());
        }
    }

    @Test
    void usesTheCallbackValidatedTargetWithoutApplyingTheDefaultPortPolicy() throws Exception {
        HeldCertificate certificate = new HeldCertificate.Builder()
                .commonName("callback.test")
                .addSubjectAlternativeName("callback.test")
                .build();
        HandshakeCertificates serverCertificates = new HandshakeCertificates.Builder()
                .heldCertificate(certificate)
                .build();
        HandshakeCertificates clientCertificates = new HandshakeCertificates.Builder()
                .addTrustedCertificate(certificate.certificate())
                .build();

        try (MockWebServer tlsServer = new MockWebServer()) {
            tlsServer.useHttps(serverCertificates.sslSocketFactory());
            tlsServer.enqueue(new MockResponse.Builder().code(204).build());
            tlsServer.start(InetAddress.getByName("127.0.0.1"), 0);
            HttpOutboundUrlPolicy defaultPolicy = new HttpOutboundUrlPolicy(host -> {
                throw new AssertionError("default policy must not resolve callback target");
            });
            OkHttpOutboundHttpTransport transport = new OkHttpOutboundHttpTransport(
                    RESPONSE_LIMIT,
                    defaultPolicy,
                    () -> new OkHttpClient.Builder().sslSocketFactory(
                            clientCertificates.sslSocketFactory(),
                            clientCertificates.trustManager()));
            String url = "https://callback.test:" + tlsServer.getPort() + "/result";
            OutboundHttpTransport.ValidatedTarget target =
                    new OutboundHttpTransport.ValidatedTarget(
                            URI.create(url),
                            java.util.List.of(InetAddress.getByName("127.0.0.1")));
            OutboundHttpTransport.Request request = new OutboundHttpTransport.Request(
                    OutboundHttpTransport.Purpose.ENCRYPTED_CALLBACK,
                    "https://callback.test:" + tlsServer.getPort(),
                    url,
                    "POST",
                    Map.of(),
                    "{}",
                    1000,
                    2000,
                    OutboundHttpTransport.ResponseMode.DISCARD_BODY,
                    target);

            OutboundHttpTransport.Response response = transport.execute(request);

            assertEquals(204, response.status());
            assertTrue(tlsServer.takeRequest(1, TimeUnit.SECONDS)
                    .getHandshakeServerNames().contains("callback.test"));
        }
    }

    @Test
    void auditLogNeverContainsPathQueryHeadersOrBodies() throws Exception {
        Logger logger = (Logger) LoggerFactory.getLogger(OkHttpOutboundHttpTransport.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        String url = baseUrl("audit-target.invalid")
                + "/private-path?token=query-secret";
        OutboundHttpTransport.Request request = new OutboundHttpTransport.Request(
                OutboundHttpTransport.Purpose.HTTP_DATA_SOURCE,
                url,
                url,
                "POST",
                Map.of("Authorization", "header-secret"),
                "body-secret",
                1000,
                2000,
                OutboundHttpTransport.ResponseMode.BOUNDED_BODY);
        try {
            transport(testPolicy(loopbackResolver())).execute(request);
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }

        String audit = appender.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .reduce("", (left, right) -> left + "\n" + right);
        assertFalse(audit.contains("private-path"));
        assertFalse(audit.contains("query-secret"));
        assertFalse(audit.contains("header-secret"));
        assertFalse(audit.contains("body-secret"));
        assertTrue(audit.contains("purpose=http_data_source"));
        assertTrue(audit.contains("authority=audit-target.invalid:" + serverPort));
        assertTrue(audit.contains("outcome=response"));
    }

    @Test
    void recordsOneBoundedMetricFromTheTerminalAuditPath() throws Exception {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        OkHttpOutboundHttpTransport transport =
                transport(testPolicy(loopbackResolver()));
        transport.setOperationalMetrics(new OperationalMetrics(registry));

        transport.execute(request(
                baseUrl("metrics-target.invalid") + "/bound",
                OutboundHttpTransport.ResponseMode.BOUNDED_BODY));

        assertEquals(1, registry.get("yicore.outbound.http.requests")
                .tags("purpose", "http_data_source", "outcome", "response",
                        "status_class", "2xx")
                .counter().count());
        assertTrue(registry.getMeters().stream()
                .flatMap(meter -> meter.getId().getTags().stream())
                .noneMatch(tag -> tag.getKey().equals("authority")
                        || tag.getKey().equals("address")
                        || tag.getValue().contains("metrics-target")));
    }

    private OutboundHttpTransport.Response execute(
            String path,
            OutboundHttpTransport.ResponseMode responseMode
    ) throws Exception {
        return transport(testPolicy(loopbackResolver())).execute(request(
                baseUrl("test-target.invalid") + path, responseMode));
    }

    private OkHttpOutboundHttpTransport transport(HttpOutboundUrlPolicy policy) {
        return new OkHttpOutboundHttpTransport(
                RESPONSE_LIMIT, policy, OkHttpClient.Builder::new);
    }

    private OutboundHttpTransport.Request request(
            String url,
            OutboundHttpTransport.ResponseMode responseMode
    ) {
        return new OutboundHttpTransport.Request(
                OutboundHttpTransport.Purpose.HTTP_DATA_SOURCE,
                url,
                url,
                "GET",
                Map.of(),
                null,
                1000,
                2000,
                responseMode);
    }

    private HttpOutboundUrlPolicy.HostResolver loopbackResolver() {
        return host -> new InetAddress[]{InetAddress.getByName("127.0.0.1")};
    }

    private OutboundHttpTransport.Request request(String url, int connectTimeoutMs,
                                                  int requestTimeoutMs) {
        return new OutboundHttpTransport.Request(
                OutboundHttpTransport.Purpose.HTTP_DATA_SOURCE,
                url, url, "GET", Map.of(), null, connectTimeoutMs, requestTimeoutMs,
                OutboundHttpTransport.ResponseMode.BOUNDED_BODY);
    }

    private static HttpOutboundUrlPolicy testPolicy(
            HttpOutboundUrlPolicy.HostResolver resolver
    ) {
        return new HttpOutboundUrlPolicy(
                resolver,
                (scheme, port) -> true,
                address -> false);
    }

    private String baseUrl(String host) {
        return "http://" + host + ":" + serverPort;
    }

    private static void respond(
            com.sun.net.httpserver.HttpExchange exchange,
            String body
    ) throws java.io.IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
