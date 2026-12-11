/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.security;

import org.junit.jupiter.api.Test;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.core.env.MapPropertySource;
import org.springframework.mock.env.MockEnvironment;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * Actuator 暴露面守卫测试：include 无论写成标量还是 YAML 列表（include[0]/include[1]）
 * 都必须被读取并受白名单约束，未配置/为空时 fail-closed 拒绝启动。
 */
class FilterConfigTest {

    private static final String INCLUDE = "management.endpoints.web.exposure.include";

    private final FilterConfig filterConfig = new FilterConfig();

    @Test
    void scalarIncludeOutsideWhitelistIsRejected() {
        MockEnvironment environment = new MockEnvironment();
        environment.setProperty(INCLUDE, "health,env");

        assertThrows(IllegalStateException.class,
                () -> filterConfig.jwtAuthFilterRegistration(
                        mock(JwtService.class), mock(AdminTokenValidator.class), environment));
    }

    @Test
    void yamlListStyleIncludeIsBoundAndUnknownEndpointIsRejected() {
        MockEnvironment environment = new MockEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("yaml-list", Map.of(
                INCLUDE + "[0]", "health",
                INCLUDE + "[1]", "env")));

        assertThrows(IllegalStateException.class,
                () -> filterConfig.jwtAuthFilterRegistration(
                        mock(JwtService.class), mock(AdminTokenValidator.class), environment));
    }

    @Test
    void missingExposureConfigurationFailsClosed() {
        MockEnvironment environment = new MockEnvironment();

        assertThrows(IllegalStateException.class,
                () -> filterConfig.jwtAuthFilterRegistration(
                        mock(JwtService.class), mock(AdminTokenValidator.class), environment));
    }

    @Test
    void blankExposureConfigurationFailsClosed() {
        MockEnvironment environment = new MockEnvironment();
        environment.setProperty(INCLUDE, "  ");

        assertThrows(IllegalStateException.class,
                () -> filterConfig.jwtAuthFilterRegistration(
                        mock(JwtService.class), mock(AdminTokenValidator.class), environment));
    }

    @Test
    void whitelistCompliantExposureAllowsStartup() {
        MockEnvironment environment = new MockEnvironment();
        environment.setProperty(INCLUDE, "health");

        FilterRegistrationBean<JwtAuthFilter> bean = filterConfig.jwtAuthFilterRegistration(
                mock(JwtService.class), mock(AdminTokenValidator.class), environment);

        assertEquals(java.util.Set.of("/api/*"), java.util.Set.copyOf(bean.getUrlPatterns()));
    }

    @Test
    void yamlListStyleWhitelistOnlyExposureAllowsStartup() {
        MockEnvironment environment = new MockEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("yaml-list", Map.of(
                INCLUDE + "[0]", "health")));

        FilterRegistrationBean<JwtAuthFilter> bean = filterConfig.jwtAuthFilterRegistration(
                mock(JwtService.class), mock(AdminTokenValidator.class), environment);

        assertEquals(java.util.Set.of("/api/*"), java.util.Set.copyOf(bean.getUrlPatterns()));
    }

    @Test
    void bodyLimitRunsAfterAuthenticationSoUnauthenticatedBodiesAreNotRead() throws Exception {
        MockEnvironment environment = new MockEnvironment().withProperty(INCLUDE, "health");
        var auth = filterConfig.jwtAuthFilterRegistration(
                mock(JwtService.class), mock(AdminTokenValidator.class), environment);
        var limit = filterConfig.engineBodyLimitFilterRegistration(
                new com.fasterxml.jackson.databind.ObjectMapper(), 1024);
        jakarta.servlet.Filter[] filters = java.util.stream.Stream.of(auth, limit)
                .sorted(java.util.Comparator.comparingInt(FilterRegistrationBean::getOrder))
                .map(FilterRegistrationBean::getFilter).toArray(jakarta.servlet.Filter[]::new);
        var chain = new org.springframework.mock.web.MockFilterChain(
                mock(jakarta.servlet.Servlet.class), filters);
        var request = new org.springframework.mock.web.MockHttpServletRequest(
                "POST", "/api/engine/flows") {
            @Override
            public jakarta.servlet.ServletInputStream getInputStream() {
                throw new AssertionError("Unauthenticated request body must not be read");
            }
        };
        var response = new org.springframework.mock.web.MockHttpServletResponse();

        chain.doFilter(request, response);

        assertEquals(401, response.getStatus());
    }

    @Test
    void authenticationBodyLimitIsBoundToAuthEndpoints() {
        FilterRegistrationBean<ContentLengthLimitFilter> bean =
                filterConfig.authBodyLimitFilterRegistration(
                        new com.fasterxml.jackson.databind.ObjectMapper(), 16 * 1024);

        assertTrue(bean.getUrlPatterns().contains("/api/auth/*"));
        assertEquals(2, bean.getOrder());
    }
}
