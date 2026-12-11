/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.security;

import com.yicore.common.exception.BizException;
import com.yicore.common.security.SecurityContext;
import com.yicore.common.web.TraceIdUtil;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletResponse;
import java.lang.reflect.Method;
import java.util.LinkedHashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class JwtAuthFilterTest {

    private final JwtService jwtService = new JwtService(
            "jwt-auth-filter-test-secret-at-least-32-bytes", 3_600_000L);

    @Test
    void validatesCurrentAdministratorBeforeEstablishingSecurityContext() throws Exception {
        AdminTokenValidator validator = mock(AdminTokenValidator.class);
        doAnswer(invocation -> {
            assertNull(SecurityContext.get());
            return null;
        }).when(validator).validate(any());
        JwtAuthFilter filter = new JwtAuthFilter(jwtService, validator);
        MockHttpServletRequest request = protectedRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilterInternal(request, response, chain);

        verify(validator).validate(any());
        assertNotNull(chain.getRequest());
        assertNull(SecurityContext.get());
    }

    @Test
    void revokedAdministratorReturns401WithoutCallingDownstream() throws Exception {
        AdminTokenValidator validator = mock(AdminTokenValidator.class);
        doThrow(new BizException(401, "令牌无效或已撤销"))
                .when(validator).validate(any());
        JwtAuthFilter filter = new JwtAuthFilter(jwtService, validator);
        MockHttpServletRequest request = protectedRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilterInternal(request, response, chain);

        assertEquals(HttpServletResponse.SC_UNAUTHORIZED, response.getStatus());
        assertNull(chain.getRequest());
        assertNull(SecurityContext.get());
    }

    @Test
    void authenticationStorageFailureReturns503WithoutCallingDownstreamOrLeakingDetails() throws Exception {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        when(jdbcTemplate.query(anyString(), org.mockito.ArgumentMatchers.<org.springframework.jdbc.core.RowMapper<Object>>any(),
                any(), any(), any())).thenThrow(
                new DataAccessResourceFailureException("jdbc-password=secret"));
        AdminTokenValidator validator = new AdminTokenValidator(jdbcTemplate);
        JwtAuthFilter filter = new JwtAuthFilter(jwtService, validator);
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        try {
            filter.doFilterInternal(protectedRequest(), response, chain);

            assertEquals(HttpServletResponse.SC_SERVICE_UNAVAILABLE, response.getStatus());
            assertTrue(response.getContentAsString().contains("\"code\":503"));
            assertTrue(response.getContentAsString().contains("\"traceId\":"));
            assertFalse(response.getContentAsString().contains("jdbc-password"));
            assertNull(chain.getRequest());
            assertNull(SecurityContext.get());
        } finally {
            TraceIdUtil.clear();
        }
    }

    @Test
    void unexpectedTokenValidationFailureDoesNotInvalidateCredentials() throws Exception {
        AdminTokenValidator validator = mock(AdminTokenValidator.class);
        doThrow(new IllegalStateException("jdbc-password=secret"))
                .when(validator).validate(any());
        JwtAuthFilter filter = new JwtAuthFilter(jwtService, validator);
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        try {
            filter.doFilterInternal(protectedRequest(), response, chain);

            assertEquals(HttpServletResponse.SC_SERVICE_UNAVAILABLE, response.getStatus());
            assertTrue(response.getContentAsString().contains("\"code\":503"));
            assertFalse(response.getContentAsString().contains("jdbc-password"));
            assertNull(chain.getRequest());
            assertNull(SecurityContext.get());
        } finally {
            TraceIdUtil.clear();
        }
    }

    @Test
    void malformedJwtStillReturns401() throws Exception {
        JwtAuthFilter filter = new JwtAuthFilter(jwtService, mock(AdminTokenValidator.class));
        MockHttpServletRequest request = protectedRequest();
        request.removeHeader("Authorization");
        request.addHeader("Authorization", "Bearer invalid-jwt");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilterInternal(request, response, chain);

        assertEquals(HttpServletResponse.SC_UNAUTHORIZED, response.getStatus());
        assertNull(chain.getRequest());
    }

    @Test
    void downstreamServletExceptionPropagatesWithoutBecomingUnauthorized() {
        AdminTokenValidator validator = mock(AdminTokenValidator.class);
        JwtAuthFilter filter = new JwtAuthFilter(jwtService, validator);
        MockHttpServletRequest request = protectedRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();
        ServletException failure = new ServletException("downstream");
        FilterChain chain = (ignoredRequest, ignoredResponse) -> {
            throw failure;
        };

        ServletException actual = org.junit.jupiter.api.Assertions.assertThrows(
                ServletException.class,
                () -> filter.doFilterInternal(request, response, chain));

        assertSame(failure, actual);
        assertNotEquals(HttpServletResponse.SC_UNAUTHORIZED, response.getStatus());
        assertNull(SecurityContext.get());
    }

    private MockHttpServletRequest protectedRequest() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/engine/flows");
        request.addHeader("Authorization", "Bearer "
                + jwtService.createToken(1L, "admin", "admin", 1L));
        return request;
    }

    @ParameterizedTest
    @CsvSource({
            "/api/auth/status, true", "/api/auth/init, true", "/api/auth/login, true",
            "/api/gateway/rpc, true", "/api/webhook/foo, true",
            "/api/gateway/rpc/anything, false", "/api/engine/gateway/providers, false",
            "/v3/api-docs, false", "/swagger-ui/index.html, false", "/error, false",
            "/api/engine/flows, false", "/api/engine/interaction-config/consumers, false",
            "/api/engine/interaction-config/keys/global, false", "/api/auth/change-password, false",
            "/api/auth/login-protection/unlock, false", "/api/other, false"
    })
    void exemptsOnlyPublicApiPaths(String path, boolean exempt) {
        assertEquals(exempt, JwtAuthFilter.shouldSkip(path));
    }

    @ParameterizedTest
    @CsvSource({"/api/engine/flows, false", "/api/webhook/trigger, true"})
    void authenticationUsesNormalizedServletPath(String path, boolean exempt) throws Exception {
        var request = new MockHttpServletRequest("POST", "/api/webhook/.." + path);
        request.setServletPath(path);
        var response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        new JwtAuthFilter(mock(JwtService.class), mock(AdminTokenValidator.class))
                .doFilter(request, response, chain);

        if (exempt) verify(chain).doFilter(request, response);
        else {
            assertEquals(HttpServletResponse.SC_UNAUTHORIZED, response.getStatus());
            verify(chain, never()).doFilter(any(), any());
        }
    }

    @Test
    void everyWebhookHandlerCarriesEncryptedWebhookAnnotation() throws Exception {
        ClassPathScanningCandidateComponentProvider scanner =
                new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
        Set<String> guardedHandlers = new LinkedHashSet<>();
        for (String basePackage : new String[] {"com.yicore.engine", "com.yicore.server"}) {
            for (BeanDefinition candidate : scanner.findCandidateComponents(basePackage)) {
                Class<?> controller = Class.forName(candidate.getBeanClassName());
                for (Method method : controller.getMethods()) {
                    String webhookPath = webhookRequestMappingPath(controller, method);
                    if (webhookPath == null) {
                        continue;
                    }
                    assertTrue(
                            method.isAnnotationPresent(
                                    com.yicore.engine.interaction.web.EncryptedWebhook.class),
                            controller.getName() + "#" + method.getName() + " 映射到 " + webhookPath
                                    + "（落入 JwtAuthFilter 的 /api/webhook/ 豁免前缀）但缺少"
                                    + " @EncryptedWebhook，未鉴权入口风险");
                    guardedHandlers.add(controller.getName() + "#" + method.getName());
                }
            }
        }
        assertFalse(guardedHandlers.isEmpty(),
                "未扫描到任何 /api/webhook handler，检查扫描包与测试 classpath");
    }

    private static String webhookRequestMappingPath(Class<?> controller, Method method) {
        RequestMapping typeMapping =
                AnnotatedElementUtils.findMergedAnnotation(controller, RequestMapping.class);
        String[] classPaths = typeMapping == null || typeMapping.path().length == 0
                ? new String[] {""}
                : typeMapping.path();
        RequestMapping methodMapping =
                AnnotatedElementUtils.findMergedAnnotation(method, RequestMapping.class);
        if (methodMapping == null) {
            return null;
        }
        String[] methodPaths = methodMapping.path().length == 0
                ? new String[] {""}
                : methodMapping.path();
        for (String classPath : classPaths) {
            for (String methodPath : methodPaths) {
                String combined = (classPath + "/" + methodPath).replaceAll("//+", "/");
                if (combined.startsWith("/api/webhook/")) {
                    return combined;
                }
            }
        }
        return null;
    }
}
