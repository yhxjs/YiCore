/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.http.transport;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

public final class HttpOutboundUrlPolicy {

    private static final int DEFAULT_DNS_TIMEOUT_MS = 5000;
    private static final AtomicInteger resolverThreadIds = new AtomicInteger();
    private static final ThreadPoolExecutor DNS_EXECUTOR = new ThreadPoolExecutor(
            4, 4, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(16), task -> {
                Thread thread = new Thread(task,
                        "yicore-outbound-dns-" + resolverThreadIds.incrementAndGet());
                thread.setDaemon(true);
                return thread;
            });

    @FunctionalInterface
    public interface HostResolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    private final HostResolver resolver;
    private final BoundedDnsResolver boundedResolver;
    private final BiPredicate<String, Integer> allowedPort;
    private final Predicate<InetAddress> rejectedAddress;

    public HttpOutboundUrlPolicy() {
        this(new BoundedDnsResolver());
    }

    HttpOutboundUrlPolicy(BoundedDnsResolver boundedResolver) {
        this.resolver = null;
        this.boundedResolver = Objects.requireNonNull(boundedResolver, "boundedResolver");
        this.allowedPort = HttpOutboundUrlPolicy::defaultPortAllowed;
        this.rejectedAddress = HttpOutboundUrlPolicy::isNonPublic;
    }

    public HttpOutboundUrlPolicy(HostResolver resolver) {
        this(resolver, HttpOutboundUrlPolicy::defaultPortAllowed,
                HttpOutboundUrlPolicy::isNonPublic);
    }

    HttpOutboundUrlPolicy(
            HostResolver resolver,
            BiPredicate<String, Integer> allowedPort,
            Predicate<InetAddress> rejectedAddress
    ) {
        this.resolver = Objects.requireNonNull(resolver, "resolver");
        this.boundedResolver = null;
        this.allowedPort = Objects.requireNonNull(allowedPort, "allowedPort");
        this.rejectedAddress = Objects.requireNonNull(rejectedAddress, "rejectedAddress");
    }

    public OutboundHttpTransport.ValidatedTarget validate(
            String urlTemplate,
            String resolvedUrl
    ) throws IOException {
        return validate(urlTemplate, resolvedUrl, allowedPort);
    }

    public OutboundHttpTransport.ValidatedTarget validate(
            String urlTemplate,
            String resolvedUrl,
            int timeoutMs
    ) throws IOException {
        return validate(urlTemplate, resolvedUrl, allowedPort, timeoutMs);
    }

    public OutboundHttpTransport.ValidatedTarget validate(
            String urlTemplate,
            String resolvedUrl,
            BiPredicate<String, Integer> requestAllowedPort
    )
            throws IOException {
        return validate(urlTemplate, resolvedUrl, requestAllowedPort, DEFAULT_DNS_TIMEOUT_MS);
    }

    public OutboundHttpTransport.ValidatedTarget validate(
            String urlTemplate,
            String resolvedUrl,
            BiPredicate<String, Integer> requestAllowedPort,
            int timeoutMs
    ) throws IOException {
        if (timeoutMs <= 0) {
            throw new IllegalArgumentException("timeoutMs must be positive");
        }
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        validateStaticOrigin(urlTemplate);
        Objects.requireNonNull(requestAllowedPort, "requestAllowedPort");
        URI uri = parse(resolvedUrl);
        String scheme = requireSupportedScheme(uri);
        requirePlainAuthority(uri);
        requireAllowedPort(uri, scheme, requestAllowedPort);
        String host = resolverHost(uri.getHost());
        InetAddress[] addresses = requirePublicAddresses(host, deadlineNanos);
        return new OutboundHttpTransport.ValidatedTarget(
                uri, Arrays.asList(addresses.clone()));
    }

    /** Authenticated gateway instances may report private business network URLs. DNS remains pinned. */
    public OutboundHttpTransport.ValidatedTarget validateGateway(String url, int timeoutMs) throws IOException {
        if (timeoutMs <= 0) throw rejected();
        URI uri = parse(url); requireSupportedScheme(uri); requirePlainAuthority(uri);
        if (uri.getFragment() != null || uri.getQuery() != null || uri.getPort() == 0 || uri.getPort() > 65535) throw rejected();
        String host = resolverHost(uri.getHost());
        InetAddress[] addresses = resolveWithinDeadline(host, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs));
        if (addresses == null || addresses.length == 0) throw new UnknownHostException(host);
        for (InetAddress address : addresses) if (address.isAnyLocalAddress() || address.isMulticastAddress() || address.isLinkLocalAddress()) throw rejected();
        return new OutboundHttpTransport.ValidatedTarget(uri, Arrays.asList(addresses));
    }

    private static String requireSupportedScheme(URI uri) {
        String scheme = uri.getScheme() == null
                ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!("http".equals(scheme) || "https".equals(scheme))) {
            throw rejected();
        }
        return scheme;
    }

    private static void requirePlainAuthority(URI uri) {
        if (uri.getRawAuthority() == null || uri.getRawAuthority().isBlank()
                || uri.getRawUserInfo() != null || uri.getHost() == null) {
            throw rejected();
        }
    }

    private static void requireAllowedPort(
            URI uri,
            String scheme,
            BiPredicate<String, Integer> requestAllowedPort
    ) {
        int port = uri.getPort() == -1
                ? ("http".equals(scheme) ? 80 : 443)
                : uri.getPort();
        if (!requestAllowedPort.test(scheme, port)) {
            throw rejected();
        }
    }

    private InetAddress[] requirePublicAddresses(String host, long deadlineNanos)
            throws IOException {
        InetAddress[] addresses = resolveWithinDeadline(host, deadlineNanos);
        if (addresses == null || addresses.length == 0) {
            throw new UnknownHostException(host);
        }
        for (InetAddress address : addresses) {
            if (rejectedAddress.test(address)) {
                throw rejected();
            }
        }
        return addresses;
    }

    private InetAddress[] resolveWithinDeadline(String host, long deadlineNanos)
            throws IOException {
        if (boundedResolver != null) {
            return boundedResolver.resolve(host, deadlineNanos);
        }
        long remainingNanos = deadlineNanos - System.nanoTime();
        if (remainingNanos <= 0) {
            throw new SocketTimeoutException("DNS validation timed out");
        }
        Future<InetAddress[]> resolution;
        try {
            resolution = DNS_EXECUTOR.submit(() -> resolver.resolve(host));
        } catch (RejectedExecutionException failure) {
            throw new SocketTimeoutException("DNS resolver capacity exhausted");
        }
        try {
            return resolution.get(remainingNanos, TimeUnit.NANOSECONDS);
        } catch (TimeoutException failure) {
            resolution.cancel(true);
            throw new SocketTimeoutException("DNS validation timed out");
        } catch (InterruptedException failure) {
            resolution.cancel(true);
            Thread.currentThread().interrupt();
            InterruptedIOException interrupted = new InterruptedIOException(
                    "DNS validation interrupted");
            interrupted.initCause(failure);
            throw interrupted;
        } catch (ExecutionException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof IOException ioFailure) {
                throw ioFailure;
            }
            if (cause instanceof RuntimeException runtimeFailure) {
                throw runtimeFailure;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new IOException("DNS validation failed", cause);
        }
    }

    private static boolean defaultPortAllowed(String scheme, int port) {
        return "http".equals(scheme) && port == 80
                || "https".equals(scheme) && port == 443;
    }

    private static void validateStaticOrigin(String template) {
        if (template == null || template.isBlank()) {
            throw rejected();
        }
        int schemeEnd = template.indexOf("://");
        if (schemeEnd <= 0) {
            throw rejected();
        }
        int originEnd = staticOriginEnd(template, schemeEnd + 3);
        if (template.substring(0, originEnd).contains("${")) {
            throw rejected();
        }
    }

    private static int staticOriginEnd(String template, int authorityStart) {
        for (int index = authorityStart; index < template.length(); index++) {
            char character = template.charAt(index);
            if (character == '/' || character == '?' || character == '#') {
                return index;
            }
        }
        return template.length();
    }

    private static URI parse(String value) {
        if (value == null || value.isBlank()) {
            throw rejected();
        }
        try {
            return URI.create(value);
        } catch (IllegalArgumentException failure) {
            throw new OutboundHttpTargetRejectedException(failure);
        }
    }

    private static String resolverHost(String host) {
        String value = host;
        if (value.startsWith("[") && value.endsWith("]")) {
            value = value.substring(1, value.length() - 1);
        }
        if (value.indexOf('%') >= 0) {
            throw rejected();
        }
        return value;
    }

    private static boolean isNonPublic(InetAddress address) {
        if (address == null || address.isAnyLocalAddress() || address.isLoopbackAddress()
                || address.isLinkLocalAddress() || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return true;
        }
        byte[] bytes = address.getAddress();
        if (bytes.length == 4) {
            return isNonPublicIpv4(bytes);
        }
        if (bytes.length != 16) {
            return true;
        }
        if (isIpv4Mapped(bytes)) {
            return isNonPublicIpv4(new byte[]{bytes[12], bytes[13], bytes[14], bytes[15]});
        }
        return isNonPublicIpv6(bytes);
    }

    private static boolean isNonPublicIpv4(byte[] address) {
        int first = unsigned(address[0]);
        int second = unsigned(address[1]);
        int third = unsigned(address[2]);
        int fourth = unsigned(address[3]);
        return first == 0
                || first == 10
                || first == 127
                || first >= 224
                || (first == 100 && second >= 64 && second <= 127)
                || (first == 169 && second == 254)
                || (first == 172 && second >= 16 && second <= 31)
                || (first == 192 && second == 0 && (third == 0 || third == 2))
                || (first == 192 && second == 88 && third == 99)
                || (first == 192 && second == 168)
                || (first == 198 && (second == 18 || second == 19))
                || (first == 198 && second == 51 && third == 100)
                || (first == 203 && second == 0 && third == 113)
                || (first == 168 && second == 63 && third == 129 && fourth == 16);
    }

    private static boolean isNonPublicIpv6(byte[] address) {
        int first = unsigned(address[0]);
        int second = unsigned(address[1]);
        int third = unsigned(address[2]);
        int fourth = unsigned(address[3]);
        return (first & 0xfe) == 0xfc
                || isIpv4Compatible(address)
                || (first == 0x00 && second == 0x64 && third == 0xff && fourth == 0x9b)
                || (first == 0x01 && second == 0x00 && allZero(address, 2, 8))
                || (first == 0x20 && second == 0x01 && (third & 0xfe) == 0)
                || (first == 0x20 && second == 0x01 && third == 0x0d && fourth == 0xb8)
                || (first == 0x20 && second == 0x01 && third == 0
                    && (fourth & 0xf0) == 0x20)
                || (first == 0x20 && second == 0x02)
                || (first == 0x3f && second == 0xff && (third & 0xf0) == 0);
    }

    private static boolean isIpv4Mapped(byte[] address) {
        return allZero(address, 0, 10)
                && unsigned(address[10]) == 0xff
                && unsigned(address[11]) == 0xff;
    }

    private static boolean isIpv4Compatible(byte[] address) {
        return allZero(address, 0, 12);
    }

    private static boolean allZero(byte[] address, int start, int end) {
        for (int index = start; index < end; index++) {
            if (address[index] != 0) {
                return false;
            }
        }
        return true;
    }

    private static int unsigned(byte value) {
        return value & 0xff;
    }

    private static OutboundHttpTargetRejectedException rejected() {
        return new OutboundHttpTargetRejectedException();
    }

}
