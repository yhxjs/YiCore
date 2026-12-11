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
import com.yicore.server.security.AdminTokenValidator;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.Set;
import static com.yicore.server.system.SystemModels.*;
import static org.junit.jupiter.api.Assertions.*;

class TenantManagementTest {
    private JdbcTemplate jdbc;
    private TransactionTemplate tx;
    private AdminTokenValidator validator;
    private TenantManagementService tenants;
    private UserManagementService users;
    private RoleManagementService roles;
    private ResourceAccessService access;
    private ResourceGrantManagementService grants;
    private LoginUser platform;
    private long first, second, firstAdmin, secondAdmin;
    private static final String PASSWORD = "Tenant-" + java.util.UUID.randomUUID();

    @BeforeEach void setup() {
        jdbc = SystemTestDatabase.create();
        jdbc.update("INSERT INTO yc_user(id, username, password_hash, must_change_password) VALUES (1, 'platform', 'unused', 0)");
        jdbc.update("INSERT INTO yc_user_role VALUES (1, 1)");
        jdbc.execute("CREATE TABLE yc_chain_draft(id BIGINT PRIMARY KEY, display_name VARCHAR(64), tenant_id BIGINT, owner_component_id BIGINT)");
        jdbc.execute("CREATE TABLE yc_chain(id BIGINT PRIMARY KEY, chain_name VARCHAR(64), chain_desc VARCHAR(128), del_flag CHAR(1) DEFAULT '0', tenant_id BIGINT)");
        jdbc.execute("CREATE TABLE yc_resource_owner(resource_type VARCHAR(32), resource_id VARCHAR(64), user_id BIGINT)");
        tx = new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
        validator = new AdminTokenValidator(jdbc); access = new ResourceAccessService(jdbc, org.mockito.Mockito.mock(com.yicore.engine.security.TenantExecutionLeases.class));
        var support = new AdministrationSupport(jdbc, new ObjectMapper(), validator, access);
        tenants = new TenantManagementService(jdbc, support); users = new UserManagementService(jdbc, support, new com.yicore.server.auth.LoginAttemptLimiter(), new org.springframework.jdbc.datasource.DataSourceTransactionManager(jdbc.getDataSource()));
        roles = new RoleManagementService(jdbc, support); grants = new ResourceGrantManagementService(jdbc, support, access);
        platform = actor(1); SecurityContext.set(platform);
        first = tenant("FIRST"); second = tenant("SECOND");
        firstAdmin = create("first-admin", first, "TENANT_ADMIN");
        secondAdmin = create("second-admin", second, "TENANT_ADMIN");
    }

    @AfterEach void clear() { SecurityContext.clear(); }

    @Test void platformSeesAllTenantsAndTenantAdministratorCreatesOnlyOwnUsers() {
        assertEquals(3, tenants.list().size());
        assertEquals(Set.of("1", Long.toString(first), Long.toString(second)),
                roles.list(null, "", 1, 100, null).getList().stream().map(RoleView::tenantId).collect(java.util.stream.Collectors.toSet()));
        assertTrue(roles.list(first, "", 1, 100, null).getList().stream().allMatch(role -> role.tenantId().equals(Long.toString(first))));
        assertEquals(3, users.list("", 1, 20, null).getTotal());
        assertEquals(1, users.list("", 1, 20, first).getTotal());
        SecurityContext.set(actor(firstAdmin));
        long id = create("first-member", first, "VIEWER");
        assertEquals(first, jdbc.queryForObject("SELECT tenant_id FROM yc_user WHERE id = ?", Long.class, id));
        assertEquals(2, users.list("", 1, 20, null).getTotal());
        assertEquals(Long.toString(first), tenants.list().getFirst().id());
        assertTrue(roles.list(null, "", 1, 100, null).getList().stream().allMatch(r -> r.tenantId().equals(Long.toString(first))));
        denied(() -> users.list("", 1, 20, second));
        denied(() -> create("forged-member", second, "VIEWER"));
        denied(() -> tx.executeWithoutResult(s -> tenants.save(null, new TenantManagementService.Save("FORGED", "伪造", "", true, null))));
    }

    @Test void foreignRolesPlatformPrivilegesAndForeignUserMutationAreRejected() {
        SecurityContext.set(actor(firstAdmin));
        denied(() -> tx.executeWithoutResult(s -> users.create(new UserRequest("bad-role", "bad", true, PASSWORD, Set.of(role(second, "VIEWER")), null, first))));
        denied(() -> tx.executeWithoutResult(s -> users.resetPassword(secondAdmin, new ResetPasswordRequest(PASSWORD, 1))));
        denied(() -> tx.executeWithoutResult(s -> users.revoke(1, 1)));
        denied(() -> tx.executeWithoutResult(s -> users.update(firstAdmin, new UserRequest("first-admin", "bad", true, null, Set.of(role(second, "TENANT_ADMIN")), 1, second))));
        SecurityContext.set(platform);
        denied(() -> tx.executeWithoutResult(s -> roles.save(null, new RoleRequest("PLATFORM_LEAK", "bad", "", true, Set.of("system:tenant:manage"), null, first))));
    }

    @Test void tenantNeedsAnAdministratorAndLastOneCannotBeDisabledDeletedOrDemoted() {
        long empty = tenant("EMPTY");
        assertEquals(400, assertThrows(BizException.class, () -> create("no-admin", empty, "VIEWER")).getCode());
        SecurityContext.set(actor(firstAdmin));
        assertEquals(400, assertThrows(BizException.class, () -> tx.executeWithoutResult(s -> users.delete(firstAdmin, 1))).getCode());
        assertEquals(400, assertThrows(BizException.class, () -> tx.executeWithoutResult(s -> users.update(firstAdmin,
                new UserRequest("first-admin", "admin", false, null, Set.of(role(first, "TENANT_ADMIN")), 1, first)))).getCode());
        assertEquals(400, assertThrows(BizException.class, () -> tx.executeWithoutResult(s -> users.update(firstAdmin,
                new UserRequest("first-admin", "admin", true, null, Set.of(role(first, "VIEWER")), 1, first)))).getCode());
        assertEquals(1, jdbc.queryForObject("SELECT enabled FROM yc_user WHERE id = ?", Integer.class, firstAdmin));
    }

    @Test void tenantDisableRevokesExistingIdentityAndBackgroundRecipients() {
        var existing = actor(firstAdmin);
        tx.executeWithoutResult(s -> tenants.save(first, new TenantManagementService.Save("FIRST", "FIRST", "", false, 1)));
        assertEquals(401, assertThrows(BizException.class, () -> validator.validate(existing)).getCode());
        assertFalse(access.allowsUser(firstAdmin, ResourceAccessService.Type.FLOW, 10, "flow:read"));
        assertEquals(400, assertThrows(BizException.class, () -> create("disabled-member", first, "VIEWER")).getCode());
    }

    @Test void resourceOwnershipAndEvenMisconfiguredGrantsCannotCrossTenantBoundary() {
        jdbc.update("INSERT INTO yc_chain_draft(id, display_name, tenant_id) VALUES (10, 'first-flow', ?), (20, 'second-flow', ?)", first, second);
        jdbc.update("INSERT INTO yc_chain(id, chain_name, tenant_id) VALUES (10, 'first-flow', ?), (20, 'second-flow', ?)", first, second);
        jdbc.update("INSERT INTO yc_resource_grant VALUES (?, 'FLOW', '20', 'flow:read')", role(first, "VIEWER"));
        long member = create("first-member", first, "VIEWER");
        jdbc.update("UPDATE yc_user SET must_change_password = 0 WHERE id = ?", member);
        SecurityContext.set(actor(member));
        denied(() -> access.require(ResourceAccessService.Type.FLOW, 20, "flow:read"));
        assertFalse(access.allowsUser(member, ResourceAccessService.Type.FLOW, 20, "flow:read"));
        SecurityContext.set(actor(firstAdmin));
        access.require(ResourceAccessService.Type.FLOW, 10, "flow:read");
        denied(() -> access.require(ResourceAccessService.Type.FLOW, 20, "flow:read"));
        assertEquals(1, grants.candidates(ResourceAccessService.Type.FLOW, "", 1, null).getTotal());
        SecurityContext.set(platform);
        denied(() -> tx.executeWithoutResult(s -> grants.save(role(first, "VIEWER"), ResourceAccessService.Type.FLOW, "20", new ResourceGrantRequest(1, Set.of("flow:read")))));
        assertEquals(2, grants.candidates(ResourceAccessService.Type.FLOW, "", 1, null).getTotal());
    }

    private long tenant(String code) { return Long.parseLong(tx.execute(s -> tenants.save(null, new TenantManagementService.Save(code, code, "", true, null)))); }
    private long role(long tenant, String code) { return jdbc.queryForObject("SELECT id FROM yc_role WHERE tenant_id = ? AND role_code = ?", Long.class, tenant, code); }
    private long create(String username, long tenant, String role) { return Long.parseLong(tx.execute(s -> users.create(new UserRequest(username, username, true, PASSWORD, Set.of(role(tenant, role)), null, tenant)))); }
    private LoginUser actor(long id) {
        var user = new LoginUser(); user.setTenantId(1L); user.setUserId(id); user.setUserName(jdbc.queryForObject("SELECT username FROM yc_user WHERE id = ?", String.class, id));
        user.setTokenVersion(jdbc.queryForObject("SELECT token_version FROM yc_user WHERE id = ?", Long.class, id)); validator.validate(user); return user;
    }
    private void denied(Runnable action) { assertEquals(403, assertThrows(BizException.class, action::run).getCode()); }
}
