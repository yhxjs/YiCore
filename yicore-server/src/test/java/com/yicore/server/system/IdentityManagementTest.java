/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.system;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.exception.BizException;
import com.yicore.common.security.LoginUser;
import com.yicore.common.security.SecurityContext;
import com.yicore.engine.security.ResourceAccessService;
import com.yicore.engine.security.TenantExecutionLeases;
import com.yicore.server.auth.AuthService;
import com.yicore.server.auth.LoginAttemptLimiter;
import com.yicore.server.security.AdminTokenValidator;
import com.yicore.server.security.JwtService;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import static com.yicore.server.system.SystemModels.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class IdentityManagementTest {
    private JdbcTemplate jdbc;
    private AdminTokenValidator validator;
    private UserManagementService users;
    private RoleManagementService roles;
    private MenuManagementService menus;
    private AuthService auth;
    private JwtService jwt;
    private TransactionTemplate tx;
    private LoginUser admin;
    private AnnotationConfigApplicationContext context;
    private ControlledPasswords passwords;
    private static final String NEXT = "NextPassword!2026";
    private static final String PASSWORD = "Identity-" + java.util.UUID.randomUUID();

    @BeforeEach
    void setUp() {
        context = new AnnotationConfigApplicationContext(Config.class);
        jdbc = context.getBean(JdbcTemplate.class);
        validator = context.getBean(AdminTokenValidator.class);
        users = context.getBean(UserManagementService.class);
        passwords = context.getBean(ControlledPasswords.class);
        var support = context.getBean(AdministrationSupport.class);
        roles = new RoleManagementService(jdbc, support);
        menus = new MenuManagementService(jdbc, support);
        jwt = new JwtService("identity-management-test-secret-at-least-32-bytes", 3_600_000);
        auth = new AuthService(jdbc, jwt, passwords);
        auth.setAdminTokenValidator(validator);
        tx = new TransactionTemplate(context.getBean(DataSourceTransactionManager.class));
        tx.executeWithoutResult(status -> auth.init("administrator", PASSWORD));
        admin = login("administrator", PASSWORD);
        SecurityContext.set(admin);
        jdbc.update("INSERT INTO yc_tenant(id, tenant_code, tenant_name) VALUES (2, 'BUSINESS', 'Business')");
        for (long id = 2; id <= 6; id++) {
            jdbc.update("INSERT INTO yc_user(id, username, password_hash, tenant_id) VALUES (?, ?, ?, 2)",
                    id, "user-" + id, "encoded:" + PASSWORD);
        }
        jdbc.update("INSERT INTO yc_role(id, tenant_id, role_code, role_name) VALUES (6, 2, 'TENANT_ADMIN', 'Tenant admin')");
        jdbc.update("INSERT INTO yc_user_role(user_id, role_id) VALUES (6, 6)");
        jdbc.update("DELETE FROM yc_audit_log");
        passwords.computations.set(0);
        passwords.transactionalComputations.set(0);
    }

    @AfterEach
    void clear() {
        SecurityContext.clear();
        context.close();
    }

    @Test
    void rolesUnionAndRevocationAreVisibleWithTheSameToken() {
        long id = createUser("business", Set.of(3L, 5L));
        LoginUser business = login("business", PASSWORD);
        assertTrue(business.getPermissions().containsAll(Set.of("flow:edit", "metrics:read")));
        assertFalse(business.isSuperAdmin());
        tx.executeWithoutResult(status -> roles.save(3L, new RoleRequest(
                "BUSINESS", "业务配置者", "", false, Set.of("flow:read"), 1, 1L)));
        validator.validate(business);
        assertEquals(Set.of(5L), business.getRoles());
        assertFalse(business.getPermissions().contains("flow:edit"));
        assertTrue(business.getPermissions().contains("metrics:read"));
        assertTrue(business.getAuthzRevision() > 1);
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM yc_user_role WHERE user_id = ?",
                Integer.class, id));
    }

    @Test
    void lastAdministratorCannotBeDisabledDeletedOrDemoted() {
        assertThrows(BizException.class, () -> tx.executeWithoutResult(status ->
                users.update(admin.getUserId(), new UserRequest(
                        "administrator", "管理员", false, null, Set.of(1L), 1, 1L))));
        assertThrows(BizException.class, () -> tx.executeWithoutResult(status ->
                users.delete(admin.getUserId(), 1)));
        assertThrows(BizException.class, () -> tx.executeWithoutResult(status ->
                users.update(admin.getUserId(), new UserRequest(
                        "administrator", "管理员", true, null, Set.of(3L), 1, 1L))));
        validator.validate(admin);
        assertTrue(admin.isSuperAdmin());
        assertEquals(1, jdbc.queryForObject("SELECT revision FROM yc_user WHERE id = ?", Integer.class,
                admin.getUserId()));
    }

    @Test
    void administratorCannotGrantPermissionsOutsideTheirOwnScope() {
        String role = tx.execute(status -> roles.save(null, new RoleRequest(
                "ACCOUNT_ADMIN", "账号管理员", "", true,
                Set.of("system:user:read", "system:user:manage", "system:role:read", "system:role:manage"), null, 1L)));
        createUser("manager", Set.of(Long.valueOf(role)));
        SecurityContext.set(login("manager", PASSWORD));
        BizException escalation = assertThrows(BizException.class, () ->
                tx.executeWithoutResult(status -> users.create(new UserRequest(
                        "new-admin", "管理员", true, PASSWORD, Set.of(1L), null, 1L))));
        assertEquals(403, escalation.getCode());
        assertThrows(BizException.class, () -> tx.executeWithoutResult(status ->
                roles.save(null, new RoleRequest("ESCALATION", "越权角色", "", true,
                        Set.of("flow:publish"), null, 1L))));
        assertThrows(BizException.class, () -> tx.executeWithoutResult(status ->
                users.resetPassword(admin.getUserId(), new ResetPasswordRequest("ChangedPassword!2026", 1))));
    }

    @Test
    void passwordResetForcesChangeAndInvalidatesPreviouslyIssuedToken() {
        long id = createUser("business", Set.of(3L));
        LoginUser original = login("business", PASSWORD);
        tx.executeWithoutResult(status -> users.resetPassword(id,
                new ResetPasswordRequest("ResetPassword!2026", 1)));
        assertThrows(BizException.class, () -> validator.validate(original));
        LoginUser reset = login("business", "ResetPassword!2026");
        assertTrue(reset.isMustChangePassword());
        assertTrue(menus.authorized(reset).isEmpty());
        SecurityContext.set(reset);
        users.changePassword(new ChangePasswordRequest("ResetPassword!2026", "FinalPassword!2026"));
        assertThrows(BizException.class, () -> validator.validate(reset));
        assertFalse(login("business", "FinalPassword!2026").isMustChangePassword());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM yc_audit_log "
                + "WHERE detail_json LIKE '%Password%'", Integer.class));
    }

    @Test
    void menusAreFilteredAndRejectCyclesOrArbitraryPageComponents() {
        createUser("viewer", Set.of(5L));
        LoginUser viewer = login("viewer", PASSWORD);
        viewer.setMustChangePassword(false);
        String navigation = menus.authorized(viewer).toString();
        assertTrue(navigation.contains("EngineFlows"));
        assertFalse(navigation.contains("SystemUsers"));
        assertFalse(navigation.contains("EngineScript"));
        assertThrows(BizException.class, () -> tx.executeWithoutResult(status ->
                menus.save(100L, new MenuRequest(101L, "business", "业务", "DIRECTORY",
                        null, "", 10, true, true, null, 1))));
        assertThrows(BizException.class, () -> tx.executeWithoutResult(status ->
                menus.save(null, new MenuRequest(null, "unsafe", "页面", "PAGE",
                        "../../private", "", 0, true, true, "flow:read", null))));
    }

    @Test
    void optimisticUpdateDoesNotOverwriteNewerUserState() {
        long id = createUser("business", Set.of(3L));
        tx.executeWithoutResult(status -> users.update(id, new UserRequest(
                "business", "新姓名", true, null, Set.of(3L), 1, 1L)));
        BizException failure = assertThrows(BizException.class, () -> tx.executeWithoutResult(status ->
                users.update(id, new UserRequest("business", "旧姓名", true, null, Set.of(5L), 1, 1L))));
        assertEquals(409, failure.getCode());
        assertEquals("新姓名", jdbc.queryForObject("SELECT display_name FROM yc_user WHERE id = ?",
                String.class, id));
    }

    private long createUser(String name, Set<Long> roleIds) {
        return Long.parseLong(tx.execute(status -> users.create(
                new UserRequest(name, name, true, PASSWORD, roleIds, null, 1L))));
    }

    private LoginUser login(String username, String password) {
        Map<String, Object> result = auth.login(username, password);
        return jwt.validateToken(result.get("token").toString(), validator);
    }

    @Test
    void slowPasswordCheckDoesNotHoldGlobalAuthorizationLock() throws Exception {
        passwords.block(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            Future<Integer> change = executor.submit(() -> change(2, "wrong"));
            try {
                assertTrue(passwords.entered.await(5, TimeUnit.SECONDS));
                Future<?> management = executor.submit(() -> {
                    SecurityContext.set(identity(1));
                    try {
                        tx.executeWithoutResult(status -> {
                            var administration = context.getBean(AdministrationSupport.class);
                            administration.lock("system:role:manage");
                            jdbc.update("UPDATE yc_role SET role_name = 'Changed' WHERE id = 5");
                            administration.changed();
                        });
                    } finally {
                        SecurityContext.clear();
                    }
                });
                management.get(2, TimeUnit.SECONDS);
                assertEquals("Changed", jdbc.queryForObject("SELECT role_name FROM yc_role WHERE id = 5", String.class));
            } finally {
                passwords.release.countDown();
            }
            assertEquals(400, change.get(5, TimeUnit.SECONDS));
            assertEquals(0, passwords.transactionalComputations.get());
        }
    }

    @Test
    void existingCallerTransactionIsSuspendedDuringPasswordComputations() {
        SecurityContext.set(identity(2));
        tx.executeWithoutResult(status -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            users.changePassword(new ChangePasswordRequest(PASSWORD, NEXT));
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
        });
        assertEquals(0, passwords.transactionalComputations.get());
        assertEquals("encoded:" + NEXT, jdbc.queryForObject("SELECT password_hash FROM yc_user WHERE id = 2", String.class));
    }

    @Test
    void accountBudgetRejectsRepeatedFailuresBeforePasswordComputation() {
        for (int attempt = 0; attempt < 5; attempt++) assertEquals(400, change(2, "wrong"));
        assertEquals(429, change(2, "wrong"));
        assertEquals(5, passwords.computations.get());
        assertEquals(400, change(3, "wrong"));
        assertEquals(6, passwords.computations.get());
    }

    @Test
    void instanceBudgetRejectsExcessConcurrentComputationsAndPermitsRecover() throws Exception {
        passwords.block(4);
        try (var executor = Executors.newFixedThreadPool(4)) {
            var pending = new ArrayList<Future<Integer>>();
            try {
                for (long id = 2; id <= 5; id++) {
                    long userId = id;
                    pending.add(executor.submit(() -> change(userId, "wrong")));
                }
                assertTrue(passwords.entered.await(5, TimeUnit.SECONDS));
                assertEquals(429, change(6, "wrong"));
                assertEquals(4, passwords.computations.get());
            } finally {
                passwords.release.countDown();
            }
            for (var request : pending) assertEquals(400, request.get(5, TimeUnit.SECONDS));
        }
        assertEquals(400, change(6, "wrong"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "password_hash = 'concurrently-replaced' | 409",
            "revision = revision + 1 | 409",
            "token_version = token_version + 1 | 401",
            "enabled = 0 | 401",
            "del_flag = 1 | 401",
            "tenant | 401"
    })
    void concurrentAccountChangesCannotBeOverwritten(String update, int expectedCode) throws Exception {
        passwords.block(1);
        try (var executor = Executors.newSingleThreadExecutor()) {
            Future<Integer> change = executor.submit(() -> change(2, PASSWORD));
            try {
                assertTrue(passwords.entered.await(5, TimeUnit.SECONDS));
                if (update.equals("tenant")) jdbc.update("UPDATE yc_tenant SET enabled = 0 WHERE id = 2");
                else jdbc.update("UPDATE yc_user SET " + update + " WHERE id = 2");
            } finally {
                passwords.release.countDown();
            }
            assertEquals(expectedCode, change.get(5, TimeUnit.SECONDS));
        }
        assertNotEquals("encoded:" + NEXT, jdbc.queryForObject("SELECT password_hash FROM yc_user WHERE id = 2", String.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM yc_audit_log", Integer.class));
    }

    @Test
    void passwordEncoderFailuresReleasePermitsAndAuditFailuresRollbackPasswordChanges() {
        passwords.fail = true;
        for (long id = 2; id <= 5; id++) {
            long userId = id;
            assertThrows(IllegalStateException.class, () -> change(userId, PASSWORD));
        }
        passwords.fail = false;
        assertEquals(400, change(6, "wrong"));
        jdbc.execute("DROP TABLE yc_audit_log");
        assertThrows(org.springframework.dao.DataAccessException.class, () -> change(6, PASSWORD));
        assertEquals("encoded:" + PASSWORD, jdbc.queryForObject("SELECT password_hash FROM yc_user WHERE id = 6", String.class));
        assertEquals(1L, jdbc.queryForObject("SELECT token_version FROM yc_user WHERE id = 6", Long.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"create", "reset"})
    void administratorHashingDoesNotBlockManagementOrRetainCallerTransaction(String operation) throws Exception {
        passwords.block(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            Future<?> write = executor.submit(() -> {
                SecurityContext.set(identity(1));
                try {
                    tx.executeWithoutResult(status -> passwordWrite(operation));
                } finally {
                    SecurityContext.clear();
                }
            });
            try {
                assertTrue(passwords.entered.await(5, TimeUnit.SECONDS));
                Future<?> management = executor.submit(() -> {
                    SecurityContext.set(identity(1));
                    try {
                        tx.executeWithoutResult(status -> {
                            context.getBean(AdministrationSupport.class).lock("system:role:manage");
                            jdbc.update("UPDATE yc_role SET role_name = 'Changed' WHERE id = 5");
                        });
                    } finally {
                        SecurityContext.clear();
                    }
                });
                management.get(2, TimeUnit.SECONDS);
            } finally {
                passwords.release.countDown();
            }
            write.get(5, TimeUnit.SECONDS);
        }
        assertEquals(0, passwords.transactionalComputations.get());
        String name = operation.equals("create") ? "new-user" : "user-2";
        assertEquals("encoded:" + NEXT, jdbc.queryForObject("SELECT password_hash FROM yc_user WHERE username = ?", String.class, name));
    }

    @ParameterizedTest
    @ValueSource(strings = {"create", "reset"})
    void administratorRevokedWhileHashingCannotWrite(String operation) throws Exception {
        passwords.block(1);
        try (var executor = Executors.newSingleThreadExecutor()) {
            Future<Integer> write = executor.submit(() -> {
                SecurityContext.set(identity(1));
                try {
                    passwordWrite(operation);
                    return 200;
                } catch (BizException failure) {
                    return failure.getCode();
                } finally {
                    SecurityContext.clear();
                }
            });
            try {
                assertTrue(passwords.entered.await(5, TimeUnit.SECONDS));
                jdbc.update("UPDATE yc_user SET token_version = token_version + 1 WHERE id = 1");
            } finally {
                passwords.release.countDown();
            }
            assertEquals(401, write.get(5, TimeUnit.SECONDS));
        }
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM yc_user WHERE username = 'new-user'", Integer.class));
        assertEquals("encoded:" + PASSWORD, jdbc.queryForObject("SELECT password_hash FROM yc_user WHERE id = 2", String.class));
    }

    @Test
    void administrativeBudgetIsSharedAcrossCreationResetAndTargetAccounts() {
        SecurityContext.set(identity(1));
        for (int attempt = 0; attempt < 30; attempt++) {
            long target = 2 + attempt % 2;
            assertEquals(409, assertThrows(BizException.class, () ->
                    users.resetPassword(target, new ResetPasswordRequest(NEXT, 99))).getCode());
        }
        assertEquals(429, assertThrows(BizException.class, () -> passwordWrite("create")).getCode());
        assertEquals(30, passwords.computations.get());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM yc_user WHERE username = 'new-user'", Integer.class));
    }

    @Test
    void resetCannotOverwriteAConcurrentPasswordChange() throws Exception {
        passwords.block(1);
        try (var executor = Executors.newSingleThreadExecutor()) {
            Future<Integer> reset = executor.submit(() -> {
                SecurityContext.set(identity(1));
                try {
                    passwordWrite("reset");
                    return 200;
                } catch (BizException failure) {
                    return failure.getCode();
                } finally {
                    SecurityContext.clear();
                }
            });
            try {
                assertTrue(passwords.entered.await(5, TimeUnit.SECONDS));
                jdbc.update("UPDATE yc_user SET password_hash = 'concurrent', revision = revision + 1, token_version = token_version + 1 WHERE id = 2");
            } finally {
                passwords.release.countDown();
            }
            assertEquals(409, reset.get(5, TimeUnit.SECONDS));
        }
        assertEquals("concurrent", jdbc.queryForObject("SELECT password_hash FROM yc_user WHERE id = 2", String.class));
    }

    private void passwordWrite(String operation) {
        if (operation.equals("create")) {
            users.create(new UserRequest("new-user", "New user", true, NEXT, Set.of(), null, 2L));
        } else {
            users.resetPassword(2, new ResetPasswordRequest(NEXT, 1));
        }
    }

    private int change(long id, String currentPassword) {
        SecurityContext.set(identity(id));
        try {
            users.changePassword(new ChangePasswordRequest(currentPassword, NEXT));
            return 200;
        } catch (BizException failure) {
            return failure.getCode();
        } finally {
            SecurityContext.clear();
        }
    }

    private LoginUser identity(long id) {
        var actor = new LoginUser();
        actor.setUserId(id); actor.setUserName(id == admin.getUserId() ? "administrator" : "user-" + id); actor.setTokenVersion(1L);
        context.getBean(AdminTokenValidator.class).validate(actor);
        return actor;
    }

    static final class ControlledPasswords implements PasswordEncoder {
        final AtomicInteger computations = new AtomicInteger();
        final AtomicInteger transactionalComputations = new AtomicInteger();
        volatile CountDownLatch entered = new CountDownLatch(0), release = new CountDownLatch(0);
        volatile boolean fail;

        void block(int calls) { entered = new CountDownLatch(calls); release = new CountDownLatch(1); }

        private void compute() {
            computations.incrementAndGet();
            if (TransactionSynchronizationManager.isActualTransactionActive()) transactionalComputations.incrementAndGet();
            entered.countDown();
            try {
                if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Password test gate timed out");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(interrupted);
            }
            if (fail) throw new IllegalStateException("Password encoder unavailable");
        }

        public String encode(CharSequence raw) { compute(); return "encoded:" + raw; }
        public boolean matches(CharSequence raw, String encoded) { compute(); return ("encoded:" + raw).equals(encoded); }
    }

    @Configuration
    @EnableTransactionManagement
    static class Config {
        @Bean JdbcTemplate jdbc() { return SystemTestDatabase.create(); }
        @Bean DataSourceTransactionManager transactionManager(JdbcTemplate jdbc) { return new DataSourceTransactionManager(jdbc.getDataSource()); }
        @Bean AdminTokenValidator validator(JdbcTemplate jdbc) { return new AdminTokenValidator(jdbc); }
        @Bean AdministrationSupport administration(JdbcTemplate jdbc, AdminTokenValidator validator) {
            return new AdministrationSupport(jdbc, new ObjectMapper(), validator,
                    new ResourceAccessService(jdbc, mock(TenantExecutionLeases.class)));
        }
        @Bean ControlledPasswords passwords() { return new ControlledPasswords(); }
        @Bean LoginAttemptLimiter passwordChecks() { return new LoginAttemptLimiter(); }
        @Bean UserManagementService users(JdbcTemplate jdbc, AdministrationSupport administration,
                                         LoginAttemptLimiter passwordChecks, DataSourceTransactionManager transactions,
                                         ControlledPasswords passwords) {
            return new UserManagementService(jdbc, administration, passwordChecks, transactions, passwords);
        }
    }
}
