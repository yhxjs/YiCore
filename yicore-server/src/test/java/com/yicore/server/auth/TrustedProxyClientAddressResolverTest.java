/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.auth;

import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TrustedProxyClientAddressResolverTest {

    @Test
    void ignoresForwardedHeaderFromUntrustedPeer() {
        TrustedProxyClientAddressResolver resolver =
                new TrustedProxyClientAddressResolver("10.0.0.0/8");

        assertEquals("198.51.100.20", resolver.resolve(request(
                "198.51.100.20", "203.0.113.7")));
    }

    @Test
    void stripsTrustedProxiesFromRightAndReturnsFirstUntrustedAddress() {
        TrustedProxyClientAddressResolver resolver =
                new TrustedProxyClientAddressResolver("10.0.0.0/8,172.16.0.0/12");

        assertEquals("203.0.113.7", resolver.resolve(request(
                "10.0.0.5", "203.0.113.7, 172.18.0.9")));
    }

    @Test
    void malformedForwardedAddressFallsBackToSocketPeer() {
        TrustedProxyClientAddressResolver resolver =
                new TrustedProxyClientAddressResolver("10.0.0.0/8");

        assertEquals("10.0.0.5", resolver.resolve(request(
                "10.0.0.5", "not-an-address")));
    }

    private static HttpServletRequest request(String remoteAddress, String forwardedFor) {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRemoteAddr()).thenReturn(remoteAddress);
        when(request.getHeader("X-Forwarded-For")).thenReturn(forwardedFor);
        return request;
    }
}
