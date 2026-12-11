/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.auth;

import com.yicore.server.config.GlobalExceptionHandler;
import com.yicore.server.security.AdminTokenValidator;
import com.yicore.server.security.JwtService;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class LoginResourceAdmissionTest {
    @Test
    void successfulLoginsDoNotResetTheSourceRequestBudget() throws Exception {
        CountingEncoder encoder = new CountingEncoder();
        MockMvc mvc = mvc(new LoginAttemptLimiter(), encoder);
        for (int index = 0; index < 30; index++) {
            login(mvc, "admin", "correct", "203.0.113.10", 200);
        }
        login(mvc, "admin", "correct", "203.0.113.10", 429);
        assertEquals(30, encoder.calls.get());
    }

    @Test
    void passwordVerificationExceptionsReleaseInstancePermits() throws Exception {
        CountingEncoder encoder = new CountingEncoder() {
            @Override
            public boolean matches(CharSequence raw, String encoded) {
                if (calls.incrementAndGet() <= 4) throw new IllegalStateException("encoder unavailable");
                return false;
            }
        };
        MockMvc mvc = mvc(new LoginAttemptLimiter(), encoder);
        for (int index = 0; index < 4; index++) {
            login(mvc, "unavailable-" + index, "203.0.113.10", 500);
        }
        login(mvc, "after-exceptions", "203.0.113.10", 401);
        assertEquals(5, encoder.calls.get());
    }

    @Test
    void oneSourceCannotResetRequestBudgetByChangingUsernamesAndWindowRecovers() throws Exception {
        MutableClock clock = new MutableClock();
        LoginAttemptLimiter limiter = new LoginAttemptLimiter(5, Duration.ofMinutes(15), 100, clock);
        CountingEncoder encoder = new CountingEncoder();
        MockMvc mvc = mvc(limiter, encoder);
        for (int index = 0; index < 30; index++) {
            login(mvc, "random-" + index, "203.0.113.10", 401);
        }
        login(mvc, "another-random", "203.0.113.10", 429);
        assertEquals(30, encoder.calls.get());
        login(mvc, "another-source", "198.51.100.8", 401);
        assertEquals(31, encoder.calls.get());
        clock.now = clock.now.plusSeconds(60);
        login(mvc, "admin", "correct", "203.0.113.10", 200);
        assertEquals(32, encoder.calls.get());
    }

    @Test
    void concurrentRequestsBeyondInstanceCapacityNeverEnterPasswordEncoderAndPermitsRecover() throws Exception {
        CountDownLatch entered = new CountDownLatch(4);
        CountDownLatch release = new CountDownLatch(1);
        CountingEncoder encoder = new CountingEncoder() {
            @Override
            public boolean matches(CharSequence raw, String encoded) {
                int call = calls.incrementAndGet();
                if (call <= 4) {
                    entered.countDown();
                    try {
                        assertTrue(release.await(10, TimeUnit.SECONDS));
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(interrupted);
                    }
                }
                return false;
            }
        };
        MockMvc mvc = mvc(new LoginAttemptLimiter(), encoder);
        try (var executor = Executors.newFixedThreadPool(4)) {
            var pending = new java.util.ArrayList<java.util.concurrent.Future<?>>();
            try {
                for (int index = 0; index < 4; index++) {
                    int request = index;
                    pending.add(executor.submit(() -> {
                        try {
                            login(mvc, "inflight-" + request, "203.0.113." + (request + 1), 401);
                        } catch (Exception failure) {
                            throw new IllegalStateException(failure);
                        }
                    }));
                }
                assertTrue(entered.await(10, TimeUnit.SECONDS));
                login(mvc, "over-capacity", "198.51.100.8", 429);
                assertEquals(4, encoder.calls.get());
            } finally {
                release.countDown();
            }
            for (var request : pending) request.get(10, TimeUnit.SECONDS);
        }
        login(mvc, "after-failures", "198.51.100.8", 401);
        assertEquals(5, encoder.calls.get());
    }

    @Test
    void accountLockRejectsCorrectPasswordFromNewSourceAndUnlockRestoresLogin() throws Exception {
        LoginAttemptLimiter limiter = new LoginAttemptLimiter();
        CountingEncoder encoder = new CountingEncoder();
        MockMvc mvc = mvc(limiter, encoder);
        for (int index = 1; index <= 99; index++) {
            login(mvc, "admin", "203.0.113." + index, 401);
        }
        assertEquals(99, encoder.calls.get());
        mvc.perform(post("/api/auth/login").with(request -> {
                    request.setRemoteAddr("198.51.100.100");
                    return request;
                }).contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"admin\",\"password\":\"wrong\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.msg").value("该账号登录失败次数过多，已被临时锁定，请稍后再试或联系管理员解锁"));
        mvc.perform(post("/api/auth/login").with(request -> {
                    request.setRemoteAddr("198.51.100.200");
                    return request;
                }).contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"admin\",\"password\":\"correct\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.msg").value("该账号登录失败次数过多，已被临时锁定，请稍后再试或联系管理员解锁"));
        assertEquals(100, encoder.calls.get(), "account lock must precede password verification");

        limiter.unlock("admin");
        login(mvc, "admin", "correct", "198.51.100.200", 200);
        assertEquals(101, encoder.calls.get());
    }

    private static MockMvc mvc(LoginAttemptLimiter limiter, PasswordEncoder encoder) {
        JdbcTemplate jdbc = com.yicore.server.system.SystemTestDatabase.create();
        jdbc.update("INSERT INTO yc_user(id, username, password_hash) VALUES (1, 'admin', '$2-test-hash')");
        JwtService jwt = mock(JwtService.class);
        when(jwt.createToken(1L, "admin", "admin", 1L)).thenReturn("valid-token");
        AuthService auth = new AuthService(jdbc, jwt, encoder);
        return MockMvcBuilders.standaloneSetup(new AuthController(auth, limiter,
                        new TrustedProxyClientAddressResolver(""), jwt, mock(AdminTokenValidator.class),
                        "unit-test-bootstrap-token-at-least-32-bytes", false, 3_600_000L))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    private static void login(MockMvc mvc, String username, String address, int expected) throws Exception {
        login(mvc, username, "wrong", address, expected);
    }

    private static void login(MockMvc mvc, String username, String password, String address, int expected) throws Exception {
        var result = mvc.perform(post("/api/auth/login").with(request -> {
                    request.setRemoteAddr(address);
                    return request;
                }).contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().is(expected));
        if (expected == 401) result.andExpect(jsonPath("$.msg").value("用户名或密码错误"));
        if (expected == 429) result.andExpect(jsonPath("$.msg").value("登录尝试过于频繁，请稍后再试"));
    }

    private static class CountingEncoder implements PasswordEncoder {
        final AtomicInteger calls = new AtomicInteger();
        public String encode(CharSequence raw) { return "unused"; }
        public boolean matches(CharSequence raw, String encoded) {
            calls.incrementAndGet();
            assertTrue(encoded.startsWith("$2"));
            return "correct".contentEquals(raw);
        }
    }

    private static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-10-05T00:00:00Z");
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId zone) { return this; }
        public Instant instant() { return now; }
    }
}
