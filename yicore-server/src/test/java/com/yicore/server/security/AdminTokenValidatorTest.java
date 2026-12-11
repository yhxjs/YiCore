/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.security;

import com.yicore.common.exception.BizException;
import com.yicore.common.security.LoginUser;
import com.yicore.common.web.TraceIdUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AdminTokenValidatorTest {

    private JdbcTemplate jdbcTemplate;
    private AdminTokenValidator validator;

    @BeforeEach
    void setUp() {
        jdbcTemplate = com.yicore.server.system.SystemTestDatabase.create();
        jdbcTemplate.update("INSERT INTO yc_user(id, username, password_hash) VALUES (1, 'admin', 'unused')");
        validator = new AdminTokenValidator(jdbcTemplate);
    }

    @AfterEach
    void clearTraceId() {
        TraceIdUtil.clear();
    }

    @Test
    void currentEnabledAdministratorIsAccepted() {
        assertDoesNotThrow(() -> validator.validate(user(1L, "admin", 1L)));
    }

    @Test
    void deletedDisabledOrChangedAdministratorIsRejected() {
        assertUnauthorized(user(2L, "admin", 1L));
        assertUnauthorized(user(1L, "renamed", 1L));
        assertUnauthorized(user(1L, "admin", 2L));

        jdbcTemplate.update("UPDATE yc_user SET del_flag = 1 WHERE id = 1");
        assertUnauthorized(user(1L, "admin", 1L));
    }

    @Test
    void missingTokenStateIsRejectedBeforeDatabaseQuery() {
        LoginUser missingVersion = user(1L, "admin", null);

        assertUnauthorized(missingVersion);
    }

    @Test
    void databaseFailureReturnsUnavailableWithoutLeakingDetails() {
        JdbcTemplate broken = mock(JdbcTemplate.class);
        when(broken.query(anyString(), org.mockito.ArgumentMatchers.<org.springframework.jdbc.core.RowMapper<Object>>any(),
                any(), any(), any())).thenThrow(
                new DataAccessResourceFailureException("jdbc-password=secret"));
        AdminTokenValidator brokenValidator = new AdminTokenValidator(broken);

        BizException failure = assertThrows(BizException.class,
                () -> brokenValidator.validate(user(1L, "admin", 1L)));

        assertEquals(503, failure.getCode());
        assertFalse(failure.getMessage().contains("jdbc-password"));
    }

    @Test
    void inFlightValidationCannotRestoreRevokedToken() throws Exception {
        CountDownLatch queryCompleted = new CountDownLatch(1);
        CountDownLatch releaseQuery = new CountDownLatch(1);
        AtomicBoolean pauseFirstQuery = new AtomicBoolean(true);
        JdbcTemplate pausedJdbc = new JdbcTemplate(jdbcTemplate.getDataSource()) {
            @Override
            public <T> java.util.List<T> query(String sql, org.springframework.jdbc.core.RowMapper<T> mapper, Object... args) {
                java.util.List<T> result = super.query(sql, mapper, args);
                if (pauseFirstQuery.compareAndSet(true, false)) {
                    queryCompleted.countDown();
                    try {
                        assertTrue(releaseQuery.await(10, TimeUnit.SECONDS), "旧查询未被放行");
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(interrupted);
                    }
                }
                return result;
            }
        };
        validator = new AdminTokenValidator(pausedJdbc);
        LoginUser oldUser = user(1L, "admin", 1L);

        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            Future<?> pendingValidation = executor.submit(() -> validator.validate(oldUser));
            try {
                assertTrue(queryCompleted.await(10, TimeUnit.SECONDS), "旧版本查询未完成");
                Future<?> revocation = executor.submit(() -> {
                    jdbcTemplate.update("UPDATE yc_user SET token_version = 2 WHERE id = 1");
                    validator.invalidateAll();
                });
                // 吊销必须可在旧数据库查询返回前完成，不能持缓存锁等数据库。
                revocation.get(10, TimeUnit.SECONDS);
                releaseQuery.countDown();

                ExecutionException failure = assertThrows(ExecutionException.class,
                        () -> pendingValidation.get(10, TimeUnit.SECONDS));
                assertEquals(401, assertInstanceOf(BizException.class, failure.getCause()).getCode());
                assertUnauthorized(oldUser);
                assertDoesNotThrow(() -> validator.validate(user(1L, "admin", 2L)));
            } finally {
                releaseQuery.countDown();
            }
        }
    }

    @Test
    void anotherInstanceRevocationIsObservedOnTheNextRequest() {
        LoginUser current = user(1L, "admin", 1L);
        validator.validate(current);
        jdbcTemplate.update("UPDATE yc_user SET enabled = 0, token_version = 2 WHERE id = 1");
        assertUnauthorized(current);
    }

    private void assertUnauthorized(LoginUser user) {
        BizException failure = assertThrows(BizException.class,
                () -> validator.validate(user));
        assertEquals(401, failure.getCode());
    }

    private static LoginUser user(Long id, String username, Long tokenVersion) {
        LoginUser user = new LoginUser(); user.setTenantId(1L);
        user.setUserId(id);
        user.setUserName(username);
        user.setNickName(username);
        user.setTokenVersion(tokenVersion);
        return user;
    }
}
