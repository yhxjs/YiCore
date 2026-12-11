/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.filter.CorsFilter;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CorsConfigTest {

    @Test
    void allowsConfiguredOriginAndRejectsUnknownOrigin() {
        new ApplicationContextRunner()
                .withUserConfiguration(CorsConfig.class)
                .withPropertyValues(
                        "yicore.security.cors-allowed-origins=http://localhost:8522")
                .run(context -> {
                    CorsFilter filter = context.getBean(CorsFilter.class);

                    MockHttpServletResponse allowed =
                            filter("http://localhost:8522", filter);
                    MockHttpServletResponse rejected =
                            filter("http://localhost:8523", filter);

                    assertEquals(200, allowed.getStatus());
                    assertEquals("http://localhost:8522",
                            allowed.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
                    assertEquals(403, rejected.getStatus());
                });
    }

    private static MockHttpServletResponse filter(String origin, CorsFilter filter) {
        MockHttpServletRequest request =
                new MockHttpServletRequest("POST", "/api/auth/init");
        request.addHeader(HttpHeaders.ORIGIN, origin);
        MockHttpServletResponse response = new MockHttpServletResponse();
        try {
            filter.doFilter(request, response, new MockFilterChain());
        } catch (Exception failure) {
            throw new AssertionError(failure);
        }
        return response;
    }
}
