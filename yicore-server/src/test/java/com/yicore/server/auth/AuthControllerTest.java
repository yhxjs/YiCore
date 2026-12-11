/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.auth;

import com.yicore.common.exception.BizException;
import com.yicore.server.auth.domain.AdminUser;
import com.yicore.server.config.GlobalExceptionHandler;
import com.yicore.server.security.AdminTokenValidator;
import com.yicore.server.security.JwtService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AuthControllerTest {

    private static final String BOOTSTRAP_TOKEN =
            "unit-test-bootstrap-token-at-least-32-bytes";

    private static AuthController controller(
            AuthService authService, LoginAttemptLimiter limiter,
            TrustedProxyClientAddressResolver resolver) {
        org.mockito.Mockito.doAnswer(invocation -> {
            java.util.function.Consumer<String> beforePasswordCheck = invocation.getArgument(2);
            beforePasswordCheck.accept(invocation.getArgument(0));
            return authService.login(invocation.getArgument(0), invocation.getArgument(1));
        }).when(authService).login(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any());
        return new AuthController(
                authService, limiter, resolver,
                org.mockito.Mockito.mock(com.yicore.server.security.JwtService.class),
                mock(com.yicore.server.security.AdminTokenValidator.class),
                BOOTSTRAP_TOKEN, false, 3_600_000L);
    }

    @Test
    void initializationWithoutBootstrapTokenIsRejected() throws Exception {
        AuthService authService = mock(AuthService.class);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(
                controller(authService, new LoginAttemptLimiter(),
                        new TrustedProxyClientAddressResolver("")))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        mvc.perform(post("/api/auth/init")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin\","
                                + "\"password\":\"strong-password-123\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.msg").value("初始化凭证无效"));

        verifyNoInteractions(authService);
    }

    @Test
    void repeatedLoginFailuresReturn429AndStopCallingPasswordVerification() throws Exception {
        AuthService authService = mock(AuthService.class);
        when(authService.login("admin", "wrong"))
                .thenThrow(new BizException(401, "用户名或密码错误"));
        LoginAttemptLimiter limiter = new LoginAttemptLimiter(
                2,
                Duration.ofMinutes(10),
                100,
                Clock.fixed(Instant.parse("2026-08-05T04:00:00Z"), ZoneOffset.UTC));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(
                        controller(authService, limiter,
                                new TrustedProxyClientAddressResolver("")))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        mvc.perform(loginRequest()).andExpect(status().isUnauthorized());
        mvc.perform(loginRequest()).andExpect(status().isTooManyRequests());
        mvc.perform(loginRequest()).andExpect(status().isTooManyRequests());

        verify(authService, times(2)).login("admin", "wrong");
    }

    @Test
    void oneAddressCannotLockTheSameAccountFromAnotherTrustedClientAddress()
            throws Exception {
        AuthService authService = mock(AuthService.class);
        when(authService.login("admin", "wrong"))
                .thenThrow(new BizException(401, "用户名或密码错误"));
        when(authService.login("admin", "correct"))
                .thenReturn(Map.of("token", "ok"));
        LoginAttemptLimiter limiter = new LoginAttemptLimiter(
                2,
                Duration.ofMinutes(10),
                100,
                Clock.fixed(Instant.parse("2026-08-05T04:00:00Z"), ZoneOffset.UTC));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller(
                        authService,
                        limiter,
                        new TrustedProxyClientAddressResolver("10.0.0.0/8")))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        mvc.perform(loginRequest("admin", "wrong", "203.0.113.10"))
                .andExpect(status().isUnauthorized());
        mvc.perform(loginRequest("admin", "wrong", "203.0.113.10"))
                .andExpect(status().isTooManyRequests());
        mvc.perform(loginRequest("admin", "correct", "203.0.113.10"))
                .andExpect(status().isTooManyRequests());
        mvc.perform(loginRequest("admin", "correct", "198.51.100.8"))
                .andExpect(status().isOk());

        verify(authService, times(2)).login("admin", "wrong");
        verify(authService).login("admin", "correct");
    }

    @Test
    void deviceBudgetStillAppliesWhenTheClientAddressChanges() throws Exception {
        AuthService authService = mock(AuthService.class);
        when(authService.login("admin", "wrong"))
                .thenThrow(new BizException(401, "用户名或密码错误"));
        when(authService.login("admin", "correct"))
                .thenReturn(Map.of("token", "ok"));
        LoginAttemptLimiter limiter = new LoginAttemptLimiter(
                2,
                Duration.ofMinutes(10),
                100,
                Clock.fixed(Instant.parse("2026-08-05T04:00:00Z"), ZoneOffset.UTC));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller(
                        authService,
                        limiter,
                        new TrustedProxyClientAddressResolver("10.0.0.0/8")))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
        String deviceId = "11111111-1111-4111-8111-111111111111";

        mvc.perform(loginRequest(
                        "admin", "wrong", "203.0.113.10", deviceId, null))
                .andExpect(status().isUnauthorized());
        mvc.perform(loginRequest(
                        "admin", "wrong", "203.0.113.10", deviceId, null))
                .andExpect(status().isTooManyRequests());
        mvc.perform(loginRequest(
                        "admin", "correct", "198.51.100.8", deviceId, null))
                .andExpect(status().isTooManyRequests());
        mvc.perform(loginRequest(
                        "admin", "correct", "198.51.100.8",
                        "22222222-2222-4222-8222-222222222222", null))
                .andExpect(status().isOk());

        verify(authService).login("admin", "correct");
    }

    @Test
    void defaultLoginResponseOmitsTokenWhileClientApiKeepsIt() throws Exception {
        AuthService authService = mock(AuthService.class);
        when(authService.login("admin", "correct"))
                .thenReturn(Map.of("token", "jwt-value", "username", "admin"));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(
                        controller(authService, new LoginAttemptLimiter(),
                                new TrustedProxyClientAddressResolver("")))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        // 默认（浏览器 SPA）：响应体不含 JWT 明文，会话仅经 HttpOnly Cookie 下发
        mvc.perform(loginRequest("admin", "correct", "203.0.113.10"))
                .andExpect(status().isOk())
                .andExpect(cookie().exists("yicore_token"))
                .andExpect(jsonPath("$.data.username").value("admin"))
                .andExpect(jsonPath("$.data.token").doesNotExist());

        // client=api（程序化客户端）：响应体显式携带 token，Cookie 行为不变
        mvc.perform(loginRequest("admin", "correct", "203.0.113.10").param("client", "api"))
                .andExpect(status().isOk())
                .andExpect(cookie().exists("yicore_token"))
                .andExpect(jsonPath("$.data.token").value("jwt-value"));
    }

    @Test
    void repeatedBadBootstrapTokensAreRateLimited() throws Exception {
        AuthService authService = mock(AuthService.class);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(
                controller(authService, new LoginAttemptLimiter(),
                        new TrustedProxyClientAddressResolver("")))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        // 前 4 次：限流窗口（maxFailures=5）未满，返回 401
        for (int attempt = 0; attempt < 4; attempt++) {
            mvc.perform(initRequest("totally-wrong-token-value-0001"))
                    .andExpect(status().isUnauthorized());
        }
        // 第 5 次错误尝试：失败后计数达到窗口上限，立即进入限流
        mvc.perform(initRequest("totally-wrong-token-value-0001"))
                .andExpect(status().isTooManyRequests());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/auth/init", "/api/auth/login"})
    void invalidAuthenticationFieldsAreRejectedBeforeServiceInvocation(String endpoint) throws Exception {
        AuthService authService = mock(AuthService.class);
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        MockMvc mvc = MockMvcBuilders.standaloneSetup(
                        controller(authService, new LoginAttemptLimiter(),
                                new TrustedProxyClientAddressResolver("")))
                .setControllerAdvice(new GlobalExceptionHandler())
                .setValidator(validator)
                .build();

        mvc.perform(post(endpoint)
                        .header("X-Bootstrap-Token", BOOTSTRAP_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"\",\"password\":\"\"}"))
                .andExpect(status().isBadRequest());

        mvc.perform(post(endpoint)
                        .header("X-Bootstrap-Token", BOOTSTRAP_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + "u".repeat(65)
                                + "\",\"password\":\"strong-password-123\"}"))
                .andExpect(status().isBadRequest());

        mvc.perform(post(endpoint)
                        .header("X-Bootstrap-Token", BOOTSTRAP_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin\",\"password\":\""
                                + "p".repeat(73) + "\"}"))
                .andExpect(status().isBadRequest());

        for (String body : java.util.List.of(
                "{}", "{\"username\":null,\"password\":null}",
                "{\"username\":\"  \",\"password\":\"strong-password-123\"}",
                "{\"username\":\"admin\",\"password\":\"" + "密".repeat(25) + "\"}",
                "{\"username\":\"admin\",\"password\":\"strong-password-123\","
                        + "\"deviceId\":\"" + "d".repeat(129) + "\"}",
                "{\"username\":\"admin\",\"password\":\"strong-password-123\","
                        + "\"sessionId\":\"" + "s".repeat(129) + "\"}")) {
            mvc.perform(post(endpoint)
                            .header("X-Bootstrap-Token", BOOTSTRAP_TOKEN)
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest());
        }

        verifyNoInteractions(authService);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/auth/init", "/api/auth/login"})
    void authenticationAcceptsExactStorageAndBcryptBoundaries(String endpoint) throws Exception {
        AuthService authService = mock(AuthService.class);
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        MockMvc mvc = MockMvcBuilders.standaloneSetup(
                        controller(authService, new LoginAttemptLimiter(),
                                new TrustedProxyClientAddressResolver("")))
                .setControllerAdvice(new GlobalExceptionHandler())
                .setValidator(validator)
                .build();
        String username = "u".repeat(64);
        for (String password : java.util.List.of("p".repeat(72), "密".repeat(24))) {
            if (endpoint.endsWith("login")) {
                when(authService.login(username, password)).thenReturn(Map.of("token", "ok"));
            }
            mvc.perform(post(endpoint).header("X-Bootstrap-Token", BOOTSTRAP_TOKEN)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}"))
                    .andExpect(status().isOk());
            if (endpoint.endsWith("login")) verify(authService).login(username, password);
            else verify(authService).init(username, password);
        }
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
    initRequest(String bootstrapToken) {
        return post("/api/auth/init")
                .header("X-Bootstrap-Token", bootstrapToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"admin\",\"password\":\"strong-password-123\"}");
    }

    @Test
    void constructorRejectsPublishedBootstrapPlaceholder() {
        org.junit.jupiter.api.Assertions.assertThrows(
                IllegalStateException.class,
                () -> new AuthController(
                        mock(AuthService.class),
                        new LoginAttemptLimiter(),
                        new TrustedProxyClientAddressResolver(""),
                        mock(com.yicore.server.security.JwtService.class),
                        mock(com.yicore.server.security.AdminTokenValidator.class),
                        "replace-with-a-long-random-bootstrap-token",
                        false,
                        3_600_000L));
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
    loginRequest() {
        return loginRequest("admin", "wrong", null);
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
    loginRequest(String username, String password, String forwardedFor) {
        return loginRequest(username, password, forwardedFor, null, null);
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
    loginRequest(
            String username,
            String password,
            String forwardedFor,
            String deviceId,
            String sessionId) {
        String signals = (deviceId == null ? "" : ",\"deviceId\":\"" + deviceId + "\"")
                + (sessionId == null ? "" : ",\"sessionId\":\"" + sessionId + "\"");
        return post("/api/auth/login")
                .with(request -> {
                    request.setRemoteAddr(forwardedFor == null
                            ? "203.0.113.10" : "10.0.0.5");
                    return request;
                })
                .header("X-Forwarded-For", forwardedFor == null ? "" : forwardedFor)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"" + username
                        + "\",\"password\":\"" + password + "\"" + signals + "}");
    }

    @Test
    void databaseEquivalentAliasesShareTheSameAddressBudgetBeforePasswordMatching() {
        Fixture fixture = fixture(equivalentUserQuery());
        assertEquals(401, failure(fixture, "admin", "203.0.113.10"));
        assertEquals(429, failure(fixture, "ádmin", "203.0.113.10"));
        assertEquals(429, failure(fixture, "a\u0301dmin", "203.0.113.10"));
        assertEquals(429, failure(fixture, "ADMIN", "203.0.113.10"));
        assertEquals(2, fixture.matches().get());
    }

    @Test
    void databaseEquivalentAliasesShareTheAccountBudgetAcrossAddresses() {
        Fixture fixture = fixture(equivalentUserQuery());
        for (int index = 0; index < 100; index++) {
            assertEquals(index == 99 ? 429 : 401,
                    failure(fixture, index % 2 == 0 ? "admin" : "ádmin", "203.0.113." + index));
        }
        assertEquals(429, failure(fixture, "a\u0301dmin", "198.51.100.10"));
        assertEquals(100, fixture.matches().get());
    }

    @SuppressWarnings("unchecked")
    private static JdbcTemplate equivalentUserQuery() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AdminUser user = new AdminUser();
        user.setId(1L);
        user.setUsername("admin");
        user.setPasswordHash("test-hash");
        user.setTokenVersion(1L);

        when(jdbc.query(anyString(), any(RowMapper.class), anyString())).thenReturn(List.of(user));
        return jdbc;
    }

    static Fixture fixture(JdbcTemplate jdbc) {
        AtomicInteger matches = new AtomicInteger();
        PasswordEncoder encoder = new PasswordEncoder() {
            @Override
            public String encode(CharSequence password) { return "test-hash"; }

            @Override
            public boolean matches(CharSequence password, String hash) {
                matches.incrementAndGet();
                return "correct".contentEquals(password);
            }
        };
        JwtService jwt = new JwtService("auth-identity-test-secret-at-least-32-bytes", 3_600_000L);
        AuthService service = new AuthService(jdbc, jwt, encoder);
        LoginAttemptLimiter limiter = new LoginAttemptLimiter(2, Duration.ofMinutes(15), 1000, Clock.systemUTC());
        return new Fixture(new AuthController(service, limiter, new TrustedProxyClientAddressResolver(""),
                jwt, mock(AdminTokenValidator.class), "unit-test-bootstrap-token-at-least-32-bytes", false, 3_600_000L), matches, limiter);
    }

    static int failure(Fixture fixture, String username, String address) {
        AuthRequest request = new AuthRequest();
        request.setUsername(username);
        request.setPassword("wrong");
        return assertThrows(BizException.class, () -> fixture.controller().login(request, "api",
                servlet(address), new MockHttpServletResponse())).getCode();
    }

    static MockHttpServletRequest servlet(String address) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(address);
        return request;
    }

    record Fixture(AuthController controller, AtomicInteger matches, LoginAttemptLimiter limiter) { }
}
