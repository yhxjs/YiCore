/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.callback;

import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.interaction.config.InteractionTargetValidator;
import com.yicore.engine.runtime.http.transport.HttpOutboundUrlPolicy;
import com.yicore.engine.runtime.http.transport.OutboundHttpTargetRejectedException;
import com.yicore.engine.runtime.http.transport.OutboundHttpTransport;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.Locale;

@Component
public final class InteractionCallbackTargetPolicy {

    @FunctionalInterface
    interface HostResolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    private final HttpOutboundUrlPolicy outboundPolicy;

    public InteractionCallbackTargetPolicy() {
        this.outboundPolicy = new HttpOutboundUrlPolicy();
    }

    InteractionCallbackTargetPolicy(HostResolver resolver) {
        this.outboundPolicy = new HttpOutboundUrlPolicy(resolver::resolve);
    }

    public String validateAndNormalizeOrigin(String value) {
        try {
            String origin = normalizeOrigin(value);
            outboundPolicy.validate(
                    origin, origin, InteractionCallbackTargetPolicy::allowedPort);
            return origin;
        } catch (UnknownHostException exception) {
            throw invalid("callbackOrigin 域名无法解析", exception);
        } catch (InterruptedIOException exception) {
            throw invalid("callbackOrigin 域名解析超时", exception);
        } catch (IOException exception) {
            throw invalid("callbackOrigin 域名无法解析", exception);
        } catch (OutboundHttpTargetRejectedException exception) {
            throw invalid("callbackOrigin 必须使用合法 HTTPS 端口并解析到公网地址", exception);
        }
    }

    public OutboundHttpTransport.ValidatedTarget validateTarget(
            String origin,
            String callbackPath,
            int timeoutMs
    ) throws IOException {
        String normalizedOrigin = normalizeOrigin(origin);
        String path = InteractionTargetValidator.validatePath(callbackPath);
        return outboundPolicy.validate(
                normalizedOrigin,
                normalizedOrigin + path,
                InteractionCallbackTargetPolicy::allowedPort,
                timeoutMs);
    }

    public OutboundHttpTransport.ValidatedTarget validateTarget(
            String origin,
            String callbackPath
    ) throws IOException {
        return validateTarget(origin, callbackPath, 5000);
    }

    private static String normalizeOrigin(String value) {
        if (value == null || value.isBlank()) {
            throw rejected();
        }
        try {
            URI uri = URI.create(value.trim());
            String rawPath = uri.getRawPath();
            int port = uri.getPort();
            if (!"https".equalsIgnoreCase(uri.getScheme())
                    || uri.getHost() == null
                    || uri.getHost().isBlank()
                    || uri.getRawUserInfo() != null
                    || (rawPath != null && !rawPath.isEmpty() && !"/".equals(rawPath))
                    || uri.getRawQuery() != null
                    || uri.getRawFragment() != null
                    || port == 0
                    || port > 65535) {
                throw rejected();
            }
            String host = uri.getHost().toLowerCase(Locale.ROOT);
            URI normalized = new URI("https", null, host, port, null, null, null);
            return normalized.toASCIIString();
        } catch (OutboundHttpTargetRejectedException exception) {
            throw exception;
        } catch (Exception exception) {
            throw rejected();
        }
    }

    private static boolean allowedPort(String scheme, int port) {
        return "https".equals(scheme) && port >= 1 && port <= 65535;
    }

    private static OutboundHttpTargetRejectedException rejected() {
        return new OutboundHttpTargetRejectedException();
    }

    private static EnginePlatformException invalid(String message, Throwable cause) {
        return new EnginePlatformException(EngineErrorCode.INVALID_REQUEST, message, cause);
    }
}
