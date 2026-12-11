/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.http.transport;

import okhttp3.Call;
import okhttp3.Connection;
import okhttp3.EventListener;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.RequestBody;
import okhttp3.ResponseBody;
import jakarta.annotation.PreDestroy;
import com.yicore.engine.observability.OperationalMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProtocolException;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

@Component
public final class OkHttpOutboundHttpTransport implements OutboundHttpTransport {

    public static final int DEFAULT_MAX_RESPONSE_BYTES = 1024 * 1024;
    private static final int MAX_CACHED_CLIENTS = 64;

    private static final Logger log =
            LoggerFactory.getLogger(OkHttpOutboundHttpTransport.class);

    private final int maxResponseBytes;
    private final HttpOutboundUrlPolicy policy;
    private final Supplier<OkHttpClient.Builder> clientBuilderFactory;
    private final Map<ClientKey, OkHttpClient> clients = new LinkedHashMap<>(16, 0.75f, true);
    private OperationalMetrics operationalMetrics;

    @Autowired
    public OkHttpOutboundHttpTransport(
            @Value("${yicore.http.max-response-bytes:1048576}") long maxResponseBytes) {
        this(validatedLimit(maxResponseBytes),
                new HttpOutboundUrlPolicy(), OkHttpClient.Builder::new);
    }

    OkHttpOutboundHttpTransport(
            int maxResponseBytes,
            HttpOutboundUrlPolicy policy,
            Supplier<OkHttpClient.Builder> clientBuilderFactory
    ) {
        if (maxResponseBytes <= 0) {
            throw new IllegalArgumentException("maxResponseBytes must be positive");
        }
        this.maxResponseBytes = maxResponseBytes;
        this.policy = Objects.requireNonNull(policy, "policy");
        this.clientBuilderFactory = Objects.requireNonNull(
                clientBuilderFactory, "clientBuilderFactory");
    }

    @Autowired(required = false)
    void setOperationalMetrics(OperationalMetrics operationalMetrics) {
        this.operationalMetrics = operationalMetrics;
    }

    @Override
    public Response execute(Request request) throws Exception {
        Objects.requireNonNull(request, "request");
        long startedNanos = System.nanoTime();
        AtomicReference<String> connectedAddress = new AtomicReference<>();
        String authority = auditAuthority(request.resolvedUrl());
        String outcome = "error";
        Integer status = null;
        try {
            OutboundHttpTransport.ValidatedTarget target =
                    request.validatedTarget() != null
                            ? request.validatedTarget()
                            : policy.validate(request.urlTemplate(), request.resolvedUrl(),
                                    remainingMillis(startedNanos, request.requestTimeoutMs()));
            authority = auditAuthority(target.uri());
            AtomicBoolean transmitted = new AtomicBoolean();
            OkHttpClient client = client(target).newBuilder()
                    .retryOnConnectionFailure(false)
                    .addNetworkInterceptor(chain -> {
                        // GET has no body on which to set isOneShot; response follow-ups
                        // (including 503 Retry-After: 0) must still obey the caller's budget.
                        if (!transmitted.compareAndSet(false, true)) {
                            throw new ProtocolException("Implicit HTTP replay is disabled");
                        }
                        return chain.proceed(chain.request());
                    })
                    .connectTimeout(request.connectTimeoutMs(), TimeUnit.MILLISECONDS)
                    .readTimeout(request.requestTimeoutMs(), TimeUnit.MILLISECONDS)
                    .writeTimeout(request.requestTimeoutMs(), TimeUnit.MILLISECONDS)
                    .callTimeout(request.requestTimeoutMs(), TimeUnit.MILLISECONDS)
                    .build();
            okhttp3.Request.Builder builder = new okhttp3.Request.Builder()
                    .url(target.url())
                    .tag(ConnectionAudit.class, new ConnectionAudit(connectedAddress));
            request.headers().forEach(builder::header);
            builder.method(request.method(), requestBody(request));

            Call call = client.newCall(builder.build());
            call.timeout().timeout(remainingMillis(startedNanos,
                    request.requestTimeoutMs()), TimeUnit.MILLISECONDS);
            try (okhttp3.Response response = call.execute()) {
                status = response.code();
                String body = responseBody(request.responseMode(), response.body());
                outcome = "response";
                var headers = new java.util.LinkedHashMap<String, String>();
                response.headers().names().forEach(name -> headers.put(name.toLowerCase(java.util.Locale.ROOT), response.header(name)));
                return new Response(status, body, headers);
            }
        } catch (OutboundHttpTargetRejectedException failure) {
            outcome = "target_rejected";
            throw failure;
        } catch (UnknownHostException failure) {
            outcome = "dns_failure";
            throw failure;
        } catch (OutboundHttpResponseTooLargeException failure) {
            outcome = "response_too_large";
            throw failure;
        } catch (InterruptedIOException failure) {
            outcome = "timeout";
            throw failure;
        } catch (IOException failure) {
            outcome = "io_failure";
            throw failure;
        } finally {
            audit(request, authority, connectedAddress.get(), outcome, status,
                    System.nanoTime() - startedNanos);
        }
    }

    private static int remainingMillis(long startedNanos, int timeoutMs)
            throws InterruptedIOException {
        long remainingNanos = TimeUnit.MILLISECONDS.toNanos(timeoutMs)
                - (System.nanoTime() - startedNanos);
        if (remainingNanos <= 0) {
            throw new java.net.SocketTimeoutException("Outbound HTTP request timed out");
        }
        return (int) Math.max(1, TimeUnit.NANOSECONDS.toMillis(remainingNanos));
    }

    private synchronized OkHttpClient client(
            OutboundHttpTransport.ValidatedTarget target
    ) {
        ClientKey key = new ClientKey(target.uri().getScheme().toLowerCase(Locale.ROOT),
                target.host().toLowerCase(Locale.ROOT), target.uri().getPort(),
                target.addresses());
        OkHttpClient cached = clients.get(key);
        if (cached != null) {
            return cached;
        }
        OkHttpClient created = Objects.requireNonNull(clientBuilderFactory.get(), "clientBuilder")
                .dns(hostname -> validatedAddresses(hostname, target))
                .proxy(Proxy.NO_PROXY)
                .followRedirects(false)
                .followSslRedirects(false)
                .eventListenerFactory(call -> new EventListener() {
                    @Override
                    public void connectionAcquired(Call call, Connection connection) {
                        ConnectionAudit audit = call.request().tag(ConnectionAudit.class);
                        if (audit != null) {
                            audit.connectedAddress().compareAndSet(
                                    null, socketAddress(connection.route().socketAddress()));
                        }
                    }
                })
                .build();
        clients.put(key, created);
        if (clients.size() > MAX_CACHED_CLIENTS) {
            ClientKey oldest = clients.keySet().iterator().next();
            clients.remove(oldest).connectionPool().evictAll();
        }
        return created;
    }

    @PreDestroy
    public synchronized void close() {
        for (OkHttpClient client : clients.values()) {
            client.connectionPool().evictAll();
            client.dispatcher().executorService().shutdown();
        }
        clients.clear();
    }

    private record ClientKey(String scheme, String host, int port, List<InetAddress> addresses) {
    }

    private record ConnectionAudit(AtomicReference<String> connectedAddress) {
    }

    private static List<InetAddress> validatedAddresses(
            String hostname,
            OutboundHttpTransport.ValidatedTarget target
    ) throws UnknownHostException {
        if (!target.host().equalsIgnoreCase(hostname)) {
            throw new UnknownHostException("Unvalidated HTTP host");
        }
        return target.addresses();
    }

    private static RequestBody requestBody(Request request) {
        String body = request.body();
        if (body == null && !requiresRequestBody(request.method())) {
            return null;
        }
        RequestBody encoded = RequestBody.create(
                (body == null ? "" : body).getBytes(StandardCharsets.UTF_8),
                contentType(request.headers()));
        // Retries belong to the caller's idempotency policy and attempt budget.
        return new RequestBody() {
            @Override public MediaType contentType() { return encoded.contentType(); }
            @Override public long contentLength() throws IOException { return encoded.contentLength(); }
            @Override public boolean isOneShot() { return true; }
            @Override public void writeTo(okio.BufferedSink sink) throws IOException { encoded.writeTo(sink); }
        };
    }

    private static boolean requiresRequestBody(String method) {
        return "POST".equals(method) || "PUT".equals(method) || "PATCH".equals(method);
    }

    private static MediaType contentType(Map<String, String> headers) {
        return headers.entrySet().stream()
                .filter(entry -> "Content-Type".equalsIgnoreCase(entry.getKey()))
                .map(Map.Entry::getValue)
                .findFirst()
                .map(MediaType::parse)
                .orElse(null);
    }

    private String responseBody(ResponseMode mode, ResponseBody responseBody)
            throws IOException {
        if (mode == ResponseMode.DISCARD_BODY || responseBody == null) {
            return "";
        }
        long contentLength = responseBody.contentLength();
        if (contentLength > maxResponseBytes) {
            throw responseTooLarge(contentLength);
        }
        byte[] body = readLimited(responseBody.byteStream());
        return new String(body, responseCharset(responseBody));
    }

    private byte[] readLimited(InputStream input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream(
                Math.min(maxResponseBytes, 8192));
        byte[] buffer = new byte[8192];
        int total = 0;
        int read;
        while ((read = input.read(buffer)) != -1) {
            if (read > maxResponseBytes - total) {
                throw responseTooLarge((long) total + read);
            }
            output.write(buffer, 0, read);
            total += read;
        }
        return output.toByteArray();
    }

    private static Charset responseCharset(ResponseBody response) {
        MediaType contentType = response.contentType();
        return contentType == null
                ? StandardCharsets.UTF_8
                : contentType.charset(StandardCharsets.UTF_8);
    }

    private OutboundHttpResponseTooLargeException responseTooLarge(long observedBytes) {
        return new OutboundHttpResponseTooLargeException(
                maxResponseBytes, observedBytes);
    }

    private static int validatedLimit(long maxResponseBytes) {
        if (maxResponseBytes <= 0 || maxResponseBytes > Integer.MAX_VALUE - 1L) {
            throw new IllegalArgumentException(
                    "yicore.http.max-response-bytes must be between 1 and 2147483646");
        }
        return (int) maxResponseBytes;
    }

    private static String auditAuthority(String url) {
        try {
            return auditAuthority(URI.create(url));
        } catch (RuntimeException ignored) {
            return "invalid";
        }
    }

    private static String auditAuthority(URI uri) {
        String host = uri.getHost();
        String scheme = uri.getScheme();
        if (host == null || scheme == null) {
            return "invalid";
        }
        int port = uri.getPort();
        if (port == -1) {
            port = "http".equalsIgnoreCase(scheme) ? 80
                    : "https".equalsIgnoreCase(scheme) ? 443 : -1;
        }
        if (port < 0) {
            return "invalid";
        }
        String normalizedHost = host.toLowerCase(Locale.ROOT);
        if (normalizedHost.indexOf(':') >= 0
                && !(normalizedHost.startsWith("[") && normalizedHost.endsWith("]"))) {
            normalizedHost = '[' + normalizedHost + ']';
        }
        return normalizedHost + ':' + port;
    }

    private static String socketAddress(InetSocketAddress address) {
        InetAddress inetAddress = address.getAddress();
        if (inetAddress == null) {
            return "none";
        }
        String host = inetAddress.getHostAddress();
        if (host.indexOf(':') >= 0) {
            host = '[' + host + ']';
        }
        return host + ':' + address.getPort();
    }

    private void audit(
            Request request,
            String authority,
            String connectedAddress,
            String outcome,
            Integer status,
            long durationNanos
    ) {
        long durationMs = TimeUnit.NANOSECONDS.toMillis(Math.max(0L, durationNanos));
        String address = connectedAddress == null ? "none" : connectedAddress;
        String statusValue = status == null ? "none" : status.toString();
        if ("response".equals(outcome)) {
            log.info("outbound_http purpose={} method={} authority={} pinnedAddress={} "
                            + "outcome={} status={} durationMs={}",
                    request.purpose().tag(), request.method(), authority, address,
                    outcome, statusValue, durationMs);
        } else {
            log.warn("outbound_http purpose={} method={} authority={} pinnedAddress={} "
                            + "outcome={} status={} durationMs={}",
                    request.purpose().tag(), request.method(), authority, address,
                    outcome, statusValue, durationMs);
        }
        if (operationalMetrics != null) {
            operationalMetrics.recordOutboundHttp(
                    request.purpose().tag(), outcome, status, durationNanos);
        }
    }
}
