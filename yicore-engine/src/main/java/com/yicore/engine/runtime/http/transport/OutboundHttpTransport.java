/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.http.transport;

import java.net.InetAddress;
import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

@FunctionalInterface
public interface OutboundHttpTransport {

    Response execute(Request request) throws Exception;

    enum Purpose {
        HTTP_DATA_SOURCE("http_data_source"),
        ENCRYPTED_CALLBACK("encrypted_callback"),
        GATEWAY_RPC("gateway_rpc");

        private final String tag;

        Purpose(String tag) {
            this.tag = tag;
        }

        public String tag() {
            return tag;
        }
    }

    enum ResponseMode {
        BOUNDED_BODY,
        DISCARD_BODY
    }

    record Request(
            Purpose purpose,
            String urlTemplate,
            String resolvedUrl,
            String method,
            Map<String, String> headers,
            String body,
            int connectTimeoutMs,
            int requestTimeoutMs,
            ResponseMode responseMode,
            ValidatedTarget validatedTarget
    ) {
        public Request {
            purpose = Objects.requireNonNull(purpose, "purpose");
            if (urlTemplate == null || urlTemplate.isBlank()) {
                throw new IllegalArgumentException("urlTemplate must not be blank");
            }
            if (resolvedUrl == null || resolvedUrl.isBlank()) {
                throw new IllegalArgumentException("resolvedUrl must not be blank");
            }
            if (method == null || !method.matches("[A-Za-z]+")) {
                throw new IllegalArgumentException("method must contain letters only");
            }
            method = method.toUpperCase(Locale.ROOT);
            headers = Map.copyOf(headers == null ? Map.of() : headers);
            if (connectTimeoutMs <= 0 || requestTimeoutMs <= 0) {
                throw new IllegalArgumentException("timeouts must be positive");
            }
            responseMode = Objects.requireNonNull(responseMode, "responseMode");
            if (validatedTarget != null) {
                if (purpose != Purpose.ENCRYPTED_CALLBACK && purpose != Purpose.GATEWAY_RPC) {
                    throw new IllegalArgumentException(
                            "only authenticated callbacks and gateways may provide a validated target");
                }
                if (!resolvedUrl.equals(validatedTarget.url())) {
                    throw new IllegalArgumentException(
                            "resolvedUrl must match the validated target");
                }
            }
        }

        public Request(
                Purpose purpose,
                String urlTemplate,
                String resolvedUrl,
                String method,
                Map<String, String> headers,
                String body,
                int connectTimeoutMs,
                int requestTimeoutMs,
                ResponseMode responseMode
        ) {
            this(purpose, urlTemplate, resolvedUrl, method, headers, body,
                    connectTimeoutMs, requestTimeoutMs, responseMode, null);
        }
    }

    final class ValidatedTarget {
        private final URI uri;
        private final List<InetAddress> addresses;

        ValidatedTarget(URI uri, List<InetAddress> addresses) {
            this.uri = Objects.requireNonNull(uri, "uri");
            this.addresses = List.copyOf(Objects.requireNonNull(
                    addresses, "addresses"));
            if (uri.getHost() == null || this.addresses.isEmpty()
                    || this.addresses.stream().anyMatch(Objects::isNull)) {
                throw new IllegalArgumentException(
                        "validated target must include a host and addresses");
            }
            host(uri);
        }

        public URI uri() {
            return uri;
        }

        public List<InetAddress> addresses() {
            return addresses;
        }

        public String url() {
            return uri.toString();
        }

        public String host() {
            return host(uri);
        }

        private static String host(URI uri) {
            String value = uri.getHost();
            if (value.startsWith("[") && value.endsWith("]")) {
                value = value.substring(1, value.length() - 1);
            }
            if (value.indexOf('%') >= 0) {
                throw new IllegalArgumentException(
                        "validated target host must not contain a zone identifier");
            }
            return value;
        }
    }

    record Response(int status, String body, Map<String, String> headers) {
        public Response(int status, String body) { this(status, body, Map.of()); }
        public Response {
            body = body == null ? "" : body;
            headers = Map.copyOf(headers);
        }
    }
}
