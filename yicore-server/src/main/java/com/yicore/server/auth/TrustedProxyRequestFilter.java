/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/** Keep the TCP peer intact while restoring HTTPS only from a configured proxy. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
final class TrustedProxyRequestFilter extends OncePerRequestFilter {
    private final TrustedProxyClientAddressResolver resolver;

    TrustedProxyRequestFilter(TrustedProxyClientAddressResolver resolver) {
        this.resolver = resolver;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        if (resolver.isSecure(request) && !request.isSecure()) {
            chain.doFilter(new HttpServletRequestWrapper(request) {
                @Override
                public boolean isSecure() {
                    return true;
                }

                @Override
                public String getScheme() {
                    return "https";
                }
            }, response);
        } else {
            chain.doFilter(request, response);
        }
    }
}
