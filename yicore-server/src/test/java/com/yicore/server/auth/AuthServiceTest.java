/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.auth;

import com.yicore.common.exception.BizException;
import com.yicore.common.security.LoginUser;
import com.yicore.server.security.AdminTokenValidator;
import com.yicore.server.security.JwtService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthServiceTest {

    private static final String PASSWORD = "AdminPassword!2026";
    private static final String NEW_PASSWORD = "NewAdminPassword!2026";

    private AuthService authService;
    private JdbcTemplate jdbcTemplate;
    private JwtService jwtService;
    private AdminTokenValidator tokenValidator;

    @BeforeEach
    void setUp() {
        jdbcTemplate = com.yicore.server.system.SystemTestDatabase.create();

        jwtService = new JwtService(
                "auth-service-h2-test-secret-at-least-32-bytes", 3_600_000L);
        tokenValidator = new AdminTokenValidator(jdbcTemplate);
        authService = new AuthService(jdbcTemplate, jwtService, new BCryptPasswordEncoder());
        authService.setAdminTokenValidator(tokenValidator);
    }

    @Test
    void status_notInitialized() {
        Map<String, Object> status = authService.status();
        assertEquals(false, status.get("initialized"));
        assertFalse(authService.isInitialized());
    }

    @Test
    void initRejectsShortPassword() {
        BizException failure = assertThrows(
                BizException.class,
                () -> authService.init("admin", "elevenchars"));

        assertEquals(400, failure.getCode());
    }

    @Test
    void initRejectsPasswordEqualToUsername() {
        BizException failure = assertThrows(
                BizException.class,
                () -> authService.init("administrator", "administrator"));

        assertEquals(400, failure.getCode());
    }

    @Test
    void init_thenInitializedTrue_andLoginReturnsToken() {
        authService.init("admin", PASSWORD);
        assertTrue(authService.isInitialized());

        Map<String, Object> login = authService.login("admin", PASSWORD);
        assertNotNull(login.get("token"));
        assertTrue(login.get("token").toString().length() > 10);
        assertEquals("admin", login.get("username"));
    }

    @Test
    void init_whenAlreadyInitialized_throws() {
        authService.init("admin", PASSWORD);
        BizException ex = assertThrows(
                BizException.class,
                () -> authService.init("another-admin", "AnotherPassword!2026"));
        assertTrue(ex.getMessage().contains("已初始化"));
    }

    @Test
    void login_wrongPassword_throws() {
        authService.init("admin", PASSWORD);
        BizException ex = assertThrows(BizException.class, () -> authService.login("admin", "wrong"));
        assertEquals(401, ex.getCode());
    }

    @Test
    void initStoresBcryptHashAtHardenedCost() {
        AuthService production = new AuthService(jdbcTemplate, jwtService);
        production.init("admin", PASSWORD);

        String hash = jdbcTemplate.queryForObject(
                "SELECT password_hash FROM yc_user WHERE username = ?",
                String.class, "admin");
        assertTrue(hash.startsWith("$2a$12$"));
    }

    @Test
    void loginRunsPasswordMatchingOnBothFailurePaths() {
        java.util.concurrent.atomic.AtomicInteger matches = new java.util.concurrent.atomic.AtomicInteger();
        PasswordEncoder countingEncoder = new PasswordEncoder() {
            private final BCryptPasswordEncoder delegate = new BCryptPasswordEncoder();

            @Override
            public String encode(CharSequence rawPassword) {
                return delegate.encode(rawPassword);
            }

            @Override
            public boolean matches(CharSequence rawPassword, String encodedPassword) {
                matches.incrementAndGet();
                return delegate.matches(rawPassword, encodedPassword);
            }

            @Override
            public boolean upgradeEncoding(String encodedPassword) {
                return delegate.upgradeEncoding(encodedPassword);
            }
        };
        AuthService countingService = new AuthService(jdbcTemplate, jwtService, countingEncoder);
        countingService.init("admin", PASSWORD);

        BizException unknownUser = assertThrows(
                BizException.class, () -> countingService.login("nobody", PASSWORD));
        int afterUnknownUser = matches.get();
        BizException wrongPassword = assertThrows(
                BizException.class, () -> countingService.login("admin", "wrong"));

        assertEquals(401, unknownUser.getCode());
        assertEquals(401, wrongPassword.getCode());
        assertTrue(afterUnknownUser >= 1, "用户不存在路径未执行 matches");
        assertTrue(matches.get() > afterUnknownUser, "密码错误路径未执行 matches");
    }

    @Test
    void hasActiveAdminMatchesAnExactTrimmedUsername() {
        authService.init("admin", PASSWORD);

        assertTrue(authService.hasActiveAdmin("  admin  "));
        assertFalse(authService.hasActiveAdmin("ADMIN"));
    }

    @Test
    void hasActiveAdminRejectsMissingUsername() {
        assertFalse(authService.hasActiveAdmin(null));
        assertFalse(authService.hasActiveAdmin("   "));
    }

    @Test
    void hasActiveAdminRejectsSoftDeletedAdministrator() {
        authService.init("admin", PASSWORD);
        jdbcTemplate.update("UPDATE yc_user SET del_flag = 1 WHERE username = ?", "admin");

        assertFalse(authService.hasActiveAdmin("admin"));
    }

    @Test
    void wipe_resetsInitialized() {
        authService.init("admin", PASSWORD);
        assertTrue(authService.isInitialized());
        authService.wipeAdminAndUninitialize();
        assertFalse(authService.isInitialized());
    }

    @Test
    void wipeAndReinitializeImmediatelyRevokesOldToken() {
        authService.init("admin", PASSWORD);
        LoginUser oldUser = parseLogin("admin", PASSWORD);
        tokenValidator.validate(oldUser);

        authService.wipeAdminAndUninitialize();
        assertThrows(BizException.class, () -> tokenValidator.validate(oldUser));

        authService.init("admin", NEW_PASSWORD);
        LoginUser newUser = parseLogin("admin", NEW_PASSWORD);
        tokenValidator.validate(newUser);
        assertThrows(BizException.class, () -> tokenValidator.validate(oldUser));
    }

    @Test
    void tokenVersionChangeImmediatelyRevokesOldToken() {
        authService.init("admin", PASSWORD);
        LoginUser oldUser = parseLogin("admin", PASSWORD);

        jdbcTemplate.update(
                "UPDATE yc_user SET token_version = token_version + 1 WHERE id = ?",
                oldUser.getUserId());

        assertThrows(BizException.class, () -> tokenValidator.validate(oldUser));
        LoginUser newUser = parseLogin("admin", PASSWORD);
        assertEquals(2L, newUser.getTokenVersion());
        tokenValidator.validate(newUser);
    }

    @Test
    void softDeleteImmediatelyRevokesOldToken() {
        authService.init("admin", PASSWORD);
        LoginUser user = parseLogin("admin", PASSWORD);

        jdbcTemplate.update("UPDATE yc_user SET del_flag = 1 WHERE id = ?", user.getUserId());

        assertThrows(BizException.class, () -> tokenValidator.validate(user));
    }

    @Test
    void concurrentInitializationCreatesExactlyOneAdministrator() throws Exception {
        TransactionTemplate transactions = new TransactionTemplate(
                new DataSourceTransactionManager(jdbcTemplate.getDataSource()));
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            Future<Boolean> first = executor.submit(() -> initializeInTransaction(
                    transactions, start, "admin-one"));
            Future<Boolean> second = executor.submit(() -> initializeInTransaction(
                    transactions, start, "admin-two"));
            start.countDown();

            int successes = (first.get() ? 1 : 0) + (second.get() ? 1 : 0);
            assertEquals(1, successes);
            assertEquals(1, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM yc_user", Integer.class));
            assertTrue(authService.isInitialized());
        }
    }

    private boolean initializeInTransaction(
            TransactionTemplate transactions, CountDownLatch start, String username)
            throws InterruptedException {
        start.await();
        try {
            transactions.executeWithoutResult(status -> authService.init(username, PASSWORD));
            return true;
        } catch (BizException failure) {
            return false;
        }
    }

    private LoginUser parseLogin(String username, String password) {
        Map<String, Object> login = authService.login(username, password);
        return jwtService.parseToken(login.get("token").toString());
    }

    @ParameterizedTest
    @CsvSource({"false,false", "false,true", "true,false", "true,true"})
    void revocationTakesEffectOnlyAfterCommit(boolean wipe, boolean rollback) throws Exception {
        authService.init("admin", PASSWORD);
        LoginUser user = parseLogin("admin", PASSWORD);
        tokenValidator.validate(user);
        TransactionTemplate transactions = new TransactionTemplate(
                new DataSourceTransactionManager(jdbcTemplate.getDataSource()));

        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            transactions.executeWithoutResult(status -> {
                revoke(wipe);
                assertDoesNotThrow(() -> executor.submit(() -> tokenValidator.validate(user))
                        .get(10, TimeUnit.SECONDS));
                if (rollback) status.setRollbackOnly();
            });
        }

        if (rollback) assertDoesNotThrow(() -> tokenValidator.validate(user));
        else assertEquals(401, assertThrows(BizException.class, () -> tokenValidator.validate(user)).getCode());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void revocationWithoutTransactionTakesEffectImmediately(boolean wipe) {
        authService.init("admin", PASSWORD);
        LoginUser user = parseLogin("admin", PASSWORD);
        tokenValidator.validate(user);
        revoke(wipe);
        assertEquals(401, assertThrows(BizException.class, () -> tokenValidator.validate(user)).getCode());
    }

    private void revoke(boolean wipe) {
        if (wipe) authService.wipeAdminAndUninitialize();
        else authService.revokeSessions("admin");
    }
}
