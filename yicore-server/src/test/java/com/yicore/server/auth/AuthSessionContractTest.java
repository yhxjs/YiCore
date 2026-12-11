/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.auth;

import com.yicore.common.security.SecurityContext;
import com.yicore.common.web.R;
import com.yicore.common.web.TraceIdUtil;
import com.yicore.server.config.GlobalExceptionHandler;
import com.yicore.server.security.AdminTokenValidator;
import com.yicore.server.security.JwtAuthFilter;
import com.yicore.server.security.JwtService;
import com.yicore.server.security.PermissionInterceptor;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AuthSessionContractTest {
    private static final String SECRET = java.util.UUID.randomUUID().toString().replace("-", "")
            + java.util.UUID.randomUUID().toString().replace("-", "");
    private static final long SESSION_LIFETIME_MS = Duration.ofHours(24).toMillis();
    private final JwtService jwt = new JwtService(SECRET, SESSION_LIFETIME_MS);
    private final JdbcTemplate jdbc = spy(com.yicore.server.system.SystemTestDatabase.create());
    private final AdminTokenValidator validator = new AdminTokenValidator(jdbc);
    private final AuthService auth = mock(AuthService.class);

    @AfterEach
    void clearContexts() {
        SecurityContext.clear();
        TraceIdUtil.clear();
    }

    @Test
    void validCookieAuthenticatesStatusAndProtectedEndpoint() throws Exception {
        matches(1);
        MockMvc mvc = mvc();
        Cookie session = session(jwt.createToken(1L, "admin", "admin", 1L));

        mvc.perform(get("/api/auth/status").cookie(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.authenticated").value(true))
                .andExpect(header().doesNotExist("Set-Cookie"));
        mvc.perform(get("/api/session-contract").cookie(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value("admin"))
                .andExpect(header().doesNotExist("Set-Cookie"));
        mvc.perform(post("/api/auth/logout").cookie(session))
                .andExpect(status().isOk())
                .andExpect(cookie().maxAge("yicore_token", 0));
        verify(auth).revokeSessions("admin");
    }

    @Test
    void activityRefreshExtendsAnOlderSessionFor24HoursWithoutExposingTheToken() throws Exception {
        matches(1);
        String olderToken = signedToken(Instant.now().minusSeconds(1800), Duration.ofHours(1));
        var response = mvc().perform(post("/api/auth/refresh").secure(true).cookie(session(olderToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.token").doesNotExist())
                .andExpect(cookie().maxAge("yicore_token", 86_400))
                .andExpect(cookie().httpOnly("yicore_token", true))
                .andExpect(cookie().secure("yicore_token", true))
                .andExpect(cookie().path("yicore_token", "/"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andReturn().getResponse();
        assertTrue(response.getHeader("Set-Cookie").contains("SameSite=Strict"));
        Claims renewed = claims(response.getCookie("yicore_token").getValue());
        assertEquals(SESSION_LIFETIME_MS,
                renewed.getExpiration().getTime() - renewed.getIssuedAt().getTime());
        assertTrue(renewed.getExpiration().after(claims(olderToken).getExpiration()));
        assertEquals(1L, ((Number) renewed.get("tokenVersion")).longValue());
        assertEquals("admin", jwt.validateToken(response.getCookie("yicore_token").getValue(), validator).getUserName());
    }

    @Test
    void missingAndExpiredSessionsCannotBeRefreshed() throws Exception {
        matches(1);
        MockMvc mvc = mvc();
        mvc.perform(post("/api/auth/refresh"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().doesNotExist("Set-Cookie"));
        String expired = signedToken(Instant.now().minus(Duration.ofHours(25)), Duration.ofHours(24));
        mvc.perform(post("/api/auth/refresh").cookie(session(expired)))
                .andExpect(status().isUnauthorized())
                .andExpect(cookie().maxAge("yicore_token", 0));
    }

    @Test
    void logoutRevokesBothTheOriginalAndRefreshedCookiesInOtherTabs() throws Exception {
        matches(1);
        doAnswer(invocation -> {
            jdbc.update("UPDATE yc_user SET token_version = token_version + 1 WHERE username = ?", "admin");
            return null;
        }).when(auth).revokeSessions("admin");
        MockMvc mvc = mvc();
        Cookie original = session(signedToken(Instant.now().minusSeconds(1800), Duration.ofHours(1)));
        Cookie renewed = mvc.perform(post("/api/auth/refresh").cookie(original))
                .andExpect(status().isOk()).andReturn().getResponse().getCookie("yicore_token");
        mvc.perform(post("/api/auth/logout").cookie(renewed))
                .andExpect(status().isOk()).andExpect(cookie().maxAge("yicore_token", 0));
        for (Cookie stale : new Cookie[]{original, renewed}) {
            mvc.perform(post("/api/auth/refresh").cookie(stale))
                    .andExpect(status().isUnauthorized()).andExpect(cookie().maxAge("yicore_token", 0));
            mvc.perform(get("/api/session-contract").cookie(stale))
                    .andExpect(status().isUnauthorized());
        }
    }

    @Test
    void disabledAccountCannotExtendItsSession() throws Exception {
        matches(1);
        Cookie session = session(jwt.createToken(1L, "admin", "admin", 1L));
        jdbc.update("UPDATE yc_user SET enabled = 0 WHERE id = 1");
        mvc().perform(post("/api/auth/refresh").cookie(session))
                .andExpect(status().isUnauthorized())
                .andExpect(cookie().maxAge("yicore_token", 0));
    }

    @Test
    void revokedCookieIsRejectedAndClearedAcrossStatusProtectedApiAndLogout() throws Exception {
        matches(0);
        MockMvc mvc = mvc();
        Cookie session = session(jwt.createToken(1L, "admin", "admin", 1L));

        mvc.perform(get("/api/auth/status").cookie(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.authenticated").value(false))
                .andExpect(cookie().maxAge("yicore_token", 0));
        mvc.perform(get("/api/session-contract").cookie(session))
                .andExpect(status().isUnauthorized())
                .andExpect(cookie().maxAge("yicore_token", 0));
        mvc.perform(post("/api/auth/logout").cookie(session))
                .andExpect(status().isUnauthorized())
                .andExpect(cookie().maxAge("yicore_token", 0));
        mvc.perform(post("/api/auth/refresh").cookie(session))
                .andExpect(status().isUnauthorized())
                .andExpect(cookie().maxAge("yicore_token", 0));
    }

    @ParameterizedTest
    @ValueSource(strings = {"invalid-jwt", ""})
    void malformedOrEmptyCookieIsClearedAcrossStatusAndProtectedApi(String token) throws Exception {
        MockMvc mvc = mvc();

        mvc.perform(get("/api/auth/status").cookie(session(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.authenticated").value(false))
                .andExpect(cookie().maxAge("yicore_token", 0));
        mvc.perform(get("/api/session-contract").cookie(session(token)))
                .andExpect(status().isUnauthorized())
                .andExpect(cookie().maxAge("yicore_token", 0));
        mvc.perform(post("/api/auth/refresh").cookie(session(token)))
                .andExpect(status().isUnauthorized())
                .andExpect(cookie().maxAge("yicore_token", 0));
    }

    @Test
    void storageFailureReturns503AndRetainsCookieForStatusProtectedApiAndLogout() throws Exception {
        doThrow(new DataAccessResourceFailureException("password=synthetic-db-secret"))
                .when(jdbc).query(anyString(),
                        org.mockito.ArgumentMatchers.<org.springframework.jdbc.core.RowMapper<Object>>any(),
                        any(), any(), any());
        MockMvc mvc = mvc();
        Cookie session = session(jwt.createToken(1L, "admin", "admin", 1L));

        mvc.perform(get("/api/auth/status").cookie(session))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.msg").value("认证服务暂时不可用"))
                .andExpect(header().doesNotExist("Set-Cookie"));
        mvc.perform(get("/api/session-contract").cookie(session))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().doesNotExist("Set-Cookie"));
        mvc.perform(post("/api/auth/logout").cookie(session))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().doesNotExist("Set-Cookie"));
        mvc.perform(post("/api/auth/refresh").cookie(session))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().doesNotExist("Set-Cookie"));
    }

    @Test
    void initializationStorageFailureReturns503WithoutClearingTheSession() throws Exception {
        matches(1);
        MockMvc mvc = mvc();
        when(auth.status()).thenThrow(new DataAccessResourceFailureException("synthetic-db-error"));

        mvc.perform(get("/api/auth/status")
                        .cookie(session(jwt.createToken(1L, "admin", "admin", 1L))))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().doesNotExist("Set-Cookie"));
    }

    @Test
    void initializationStorageFailureRetainsItsCauseForSafeServerDiagnostics() {
        var cause = new DataAccessResourceFailureException("password=synthetic-db-secret",
                new java.sql.SQLException("secret SQL parameters", "08001", 1045));
        when(auth.status()).thenThrow(cause);
        AuthController controller = new AuthController(auth, new LoginAttemptLimiter(),
                new TrustedProxyClientAddressResolver(""), jwt, validator,
                "auth-session-bootstrap-secret-at-least-32-bytes", false, 3_600_000L);

        com.yicore.common.exception.BizException failure = assertThrows(
                com.yicore.common.exception.BizException.class,
                () -> controller.status(new org.springframework.mock.web.MockHttpServletRequest(),
                        new org.springframework.mock.web.MockHttpServletResponse()));

        assertSame(cause, failure.getCause());
    }

    @Test
    void explicitBearerOverridesCookieForStatusAndProtectedApi() throws Exception {
        matches(1);
        MockMvc mvc = mvc();
        String bearer = "Bearer " + jwt.createToken(1L, "admin", "admin", 1L);

        mvc.perform(get("/api/auth/status").header("Authorization", bearer)
                        .cookie(session("invalid-cookie")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.authenticated").value(true))
                .andExpect(header().doesNotExist("Set-Cookie"));
        mvc.perform(get("/api/session-contract").header("Authorization", bearer)
                        .cookie(session("invalid-cookie")))
                .andExpect(status().isOk());
    }

    private void matches(int count) {
        if (count > 0) jdbc.update("INSERT INTO yc_user(id, username, password_hash) VALUES (1, 'admin', 'unused')");
    }

    private MockMvc mvc() {
        when(auth.status()).thenReturn(Map.of("initialized", true));
        AuthController controller = new AuthController(auth, new LoginAttemptLimiter(),
                new TrustedProxyClientAddressResolver(""), jwt, validator,
                "auth-session-bootstrap-secret-at-least-32-bytes", false, SESSION_LIFETIME_MS);
        return MockMvcBuilders.standaloneSetup(controller, new ProtectedController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .addInterceptors(new PermissionInterceptor())
                .addFilters(new JwtAuthFilter(jwt, validator))
                .build();
    }

    private static Cookie session(String token) {
        return new Cookie("yicore_token", token);
    }

    private static Claims claims(String token) throws Exception {
        return Jwts.parser().verifyWith(Keys.hmacShaKeyFor(
                MessageDigest.getInstance("SHA-256").digest(SECRET.getBytes(StandardCharsets.UTF_8))))
                .build().parseSignedClaims(token).getPayload();
    }

    private static String signedToken(Instant issuedAt, Duration lifetime) throws Exception {
        return Jwts.builder().claim("userId", 1L).claim("username", "admin")
                .claim("nickName", "admin").claim("tokenVersion", 1L)
                .issuedAt(Date.from(issuedAt)).expiration(Date.from(issuedAt.plus(lifetime)))
                .signWith(Keys.hmacShaKeyFor(MessageDigest.getInstance("SHA-256")
                        .digest(SECRET.getBytes(StandardCharsets.UTF_8)))).compact();
    }

    @RestController
    @com.yicore.common.security.RequirePermission
    static class ProtectedController {
        @GetMapping("/api/session-contract")
        R<String> currentUser() {
            return R.ok(SecurityContext.currentUsername());
        }
    }
}
