/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletResponse;
import org.eclipse.jetty.ee11.servlet.FilterHolder;
import org.eclipse.jetty.ee11.servlet.ServletContextHandler;
import org.eclipse.jetty.ee11.servlet.ServletHolder;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.charset.StandardCharsets;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.EnumSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ContentLengthLimitFilterTest {

    private final ContentLengthLimitFilter filter = new ContentLengthLimitFilter(6, new ObjectMapper());

    @Test
    void rejectsOversizedDeclaredBodyBeforeDispatch() throws Exception {
        MockHttpServletRequest request = request("1234567");
        request.addHeader("Content-Length", "7");
        assertRejected(request);
    }

    @Test
    void rejectsChunkedBodyWithoutDeclaredLengthBeforeDispatch() throws Exception {
        MockHttpServletRequest request = request("1234567");
        request.addHeader("Transfer-Encoding", "chunked");
        assertRejected(request);
    }

    @Test
    void countsUtf8BytesRatherThanCharacters() throws Exception {
        assertRejected(request("中文啊"));
    }

    @Test
    void rejectsBodyLargerThanItsDeclaredLength() throws Exception {
        MockHttpServletRequest request = request("1234567");
        request.addHeader("Content-Length", "2");
        assertRejected(request);
    }

    @Test
    void preservesTheExactBoundaryBodyForDownstreamReaders() throws Exception {
        MockHttpServletRequest request = request("中文");
        AtomicReference<String> body = new AtomicReference<>();
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (wrapped, ignored) -> body.set(
                new String(((HttpServletRequest) wrapped).getInputStream().readAllBytes(), StandardCharsets.UTF_8)));

        assertEquals(200, response.getStatus());
        assertEquals("中文", body.get());
    }

    @Test
    void permitsBodylessRequests() throws Exception {
        AtomicBoolean called = new AtomicBoolean();
        filter.doFilter(request(""), new MockHttpServletResponse(), (request, response) -> called.set(true));
        assertTrue(called.get());
    }

    @Test
    void jettyRejectsChunkedHttpBodiesAndPreservesTheAcceptedBody() throws Exception {
        Server server = new Server();
        ServerConnector connector = new ServerConnector(server);
        connector.setHost("127.0.0.1");
        connector.setPort(0);
        server.addConnector(connector);
        ServletContextHandler context = new ServletContextHandler("/");
        context.addServlet(new ServletHolder(new EchoServlet()), "/api/engine/body");
        context.addFilter(new FilterHolder(filter), "/*", EnumSet.of(DispatcherType.REQUEST));
        server.setHandler(context);
        try {
            server.start();
            int port = connector.getLocalPort();
            URI uri = URI.create("http://127.0.0.1:" + port + "/api/engine/body");
            try (HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
                HttpRequest oversized = chunked(uri, "1234567");
                assertEquals(413, client.send(oversized, HttpResponse.BodyHandlers.ofString()).statusCode());
                HttpResponse<String> accepted = client.send(chunked(uri, "中文"), HttpResponse.BodyHandlers.ofString());
                assertEquals(200, accepted.statusCode());
                assertEquals("中文", accepted.body());
            }
        } finally {
            server.stop();
        }
    }

    private static HttpRequest chunked(URI uri, String body) {
        return HttpRequest.newBuilder(uri).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofInputStream(
                        () -> new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)))).build();
    }

    public static class EchoServlet extends HttpServlet {
        @Override
        protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
            response.setContentType("text/plain;charset=UTF-8");
            response.getWriter().write(new String(request.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private void assertRejected(MockHttpServletRequest request) throws Exception {
        AtomicBoolean called = new AtomicBoolean();
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, (ignoredRequest, ignoredResponse) -> called.set(true));
        assertEquals(413, response.getStatus());
        assertFalse(called.get());
        assertEquals(413, new ObjectMapper().readTree(response.getContentAsString()).path("code").asInt());
    }

    private static MockHttpServletRequest request(String body) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/engine/flows");
        request.setContentType("application/json");
        request.setCharacterEncoding(StandardCharsets.UTF_8.name());
        request.setContent(body.getBytes(StandardCharsets.UTF_8));
        return request;
    }
}
