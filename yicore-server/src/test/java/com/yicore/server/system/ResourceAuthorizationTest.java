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
import com.yicore.engine.security.ResourceAccessService.Type;
import com.yicore.server.security.AdminTokenValidator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Set;

import static com.yicore.server.system.SystemModels.*;
import static org.junit.jupiter.api.Assertions.*;

class ResourceAuthorizationTest {
    private JdbcTemplate jdbc;
    private ResourceAccessService resources;
    private ResourceGrantManagementService grants;
    private UserManagementService users;
    private TransactionTemplate tx;
    private LoginUser manager;
    private LoginUser member;

    @BeforeEach
    void setUp() {
        jdbc = SystemTestDatabase.create();
        jdbc.update("INSERT INTO yc_user(id, username, password_hash) VALUES (1, 'admin', 'unused'), (2, 'manager', 'unused'), (3, 'member', 'unused')");
        jdbc.update("INSERT INTO yc_role(id, role_code, role_name) VALUES (6, 'LIMITED_ADMIN', '受限管理员'), (7, 'TARGET', '目标角色')");
        jdbc.update("INSERT INTO yc_user_role VALUES (1, 1), (2, 6), (3, 7)");
        for (String permission : List.of("flow:read", "flow:edit", "flow:create", "component:use",
                "datasource:use", "system:resource:grant", "system:user:manage")) {
            jdbc.update("INSERT INTO yc_role_permission VALUES (6, ?)", permission);
        }
        jdbc.update("INSERT INTO yc_role_permission VALUES (7, 'flow:read'), (7, 'flow:edit')");
        jdbc.execute("CREATE TABLE yc_chain(id BIGINT PRIMARY KEY, tenant_id BIGINT DEFAULT 1, chain_name VARCHAR(64), chain_desc VARCHAR(128), create_by VARCHAR(64), del_flag VARCHAR(1) DEFAULT '0')");
        jdbc.execute("CREATE TABLE yc_chain_draft(id BIGINT PRIMARY KEY, tenant_id BIGINT DEFAULT 1, display_name VARCHAR(128), owner_component_id BIGINT)");
        jdbc.execute("CREATE TABLE yc_script(id BIGINT PRIMARY KEY, tenant_id BIGINT DEFAULT 1, script_name VARCHAR(64), create_by VARCHAR(64), del_flag VARCHAR(1) DEFAULT '0')");
        jdbc.update("INSERT INTO yc_chain(id, chain_name, create_by) VALUES (11, 'own-flow', 'manager'), (12, 'private-flow', 'admin')");
        SystemTestDatabase.load(jdbc, Set.of("yc_resource_owner"));
        jdbc.update("INSERT INTO yc_resource_owner(resource_type, resource_id, user_id) VALUES ('FLOW', '11', 2), ('FLOW', '12', 1)");
        jdbc.execute("CREATE TABLE yc_data_operation(id BIGINT PRIMARY KEY, tenant_id BIGINT DEFAULT 1, operation_code VARCHAR(128), del_flag CHAR(1) DEFAULT '0')");
        jdbc.update("INSERT INTO yc_data_operation(id, operation_code) VALUES (21, 'private-data')");
        jdbc.update("INSERT INTO yc_chain_draft(id, display_name) SELECT id, chain_name FROM yc_chain");
        resources = new ResourceAccessService(jdbc, org.mockito.Mockito.mock(com.yicore.engine.security.TenantExecutionLeases.class));
        var validator = new AdminTokenValidator(jdbc);
        var administration = new AdministrationSupport(jdbc, new ObjectMapper(), validator, resources);
        grants = new ResourceGrantManagementService(jdbc, administration, resources);
        users = new UserManagementService(jdbc, administration, new com.yicore.server.auth.LoginAttemptLimiter(), new org.springframework.jdbc.datasource.DataSourceTransactionManager(jdbc.getDataSource()));
        tx = new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
        manager = identity(2L, "manager", validator);
        member = identity(3L, "member", validator);
        SecurityContext.set(manager);
    }

    @AfterEach
    void clear() { SecurityContext.clear(); }

    @Test
    void batchCapabilitiesIntersectRoleAndResourceAndObserveRevocation() {
        tx.executeWithoutResult(status -> grants.save(7, Type.FLOW, "11", new ResourceGrantRequest(1, Set.of("flow:read"))));
        SecurityContext.set(member);
        var capabilities = resources.permissions(Type.FLOW, List.of(11L, 12L));
        assertEquals(Set.of("flow:read"), capabilities.get("11"));
        assertEquals(Set.of(), capabilities.get("12"));
        jdbc.update("DELETE FROM yc_resource_grant WHERE role_id = 7");
        assertEquals(Set.of(), resources.permissions(Type.FLOW, List.of(11L)).get("11"));
        SecurityContext.set(manager);
        assertTrue(resources.permissions(Type.FLOW, List.of(11L)).get("11").contains("flow:edit"));
        assertFalse(resources.permissions(Type.FLOW, List.of(11L)).get("11").contains("flow:publish"));
    }

    @Test
    void backgroundRecipientsAreReauthorizedAfterRoleRevocationAndUserDisable() {
        jdbc.update("UPDATE yc_user SET must_change_password = 0 WHERE id = 3");
        tx.executeWithoutResult(status -> grants.save(7, Type.FLOW, "11", new ResourceGrantRequest(1, Set.of("flow:read"))));
        assertTrue(resources.allowsUser(3L, Type.FLOW, 11L, "flow:read"));
        jdbc.update("DELETE FROM yc_role_permission WHERE role_id = 7 AND permission_code = 'flow:read'");
        assertFalse(resources.allowsUser(3L, Type.FLOW, 11L, "flow:read"));
        jdbc.update("INSERT INTO yc_role_permission VALUES (7, 'flow:read')");
        jdbc.update("UPDATE yc_user SET enabled = 0 WHERE id = 3");
        assertFalse(resources.allowsUser(3L, Type.FLOW, 11L, "flow:read"));
    }

    @Test
    void ownershipDoesNotCreateOperationPermission() {
        assertEquals(2L, jdbc.queryForObject("SELECT user_id FROM yc_resource_owner WHERE resource_type = 'FLOW' AND resource_id = '11'", Long.class));
        assertTrue(resources.allows(manager, Type.FLOW, "11", "flow:edit"));
        assertFalse(resources.allows(manager, Type.FLOW, "11", "flow:publish"));
        assertFalse(resources.allows(member, Type.FLOW, "11", "flow:read"));
    }

    @Test
    void resourceRevocationIsEffectiveWithoutReplacingTheMembersIdentity() {
        tx.executeWithoutResult(status -> grants.save(7, Type.FLOW, "11", new ResourceGrantRequest(1, Set.of("flow:read"))));
        assertTrue(resources.allows(member, Type.FLOW, "11", "flow:read"));
        assertFalse(resources.allows(member, Type.FLOW, "11", "flow:edit"));
        tx.executeWithoutResult(status -> grants.save(7, Type.FLOW, "11", new ResourceGrantRequest(2, Set.of())));
        assertFalse(resources.allows(member, Type.FLOW, "11", "flow:read"));
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM yc_audit_log WHERE action_code = 'resource:grant'", Integer.class));
    }

    @Test
    void administratorCannotGrantOrAssignRoleWithResourcesOutsideTheirScope() {
        BizException failure = assertThrows(BizException.class, () -> tx.executeWithoutResult(status ->
                grants.save(7, Type.FLOW, "12", new ResourceGrantRequest(1, Set.of("flow:read")))));
        assertEquals(403, failure.getCode());
        assertEquals(1, jdbc.queryForObject("SELECT revision FROM yc_role WHERE id = 7", Integer.class));
        jdbc.update("INSERT INTO yc_resource_grant VALUES (7, 'FLOW', '12', 'flow:read')");
        assertEquals(403, assertThrows(BizException.class, () -> tx.executeWithoutResult(status -> users.create(
                new UserRequest("new-user", "新用户", true, "Strong-Temp!2026", Set.of(7L), null, 1L)))).getCode());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM yc_user WHERE username = 'new-user'", Integer.class));
    }

    @Test
    void staleGrantSaveCannotOverwriteNewerPermissions() {
        tx.executeWithoutResult(status -> grants.save(7, Type.FLOW, "11", new ResourceGrantRequest(1, Set.of("flow:read"))));
        assertEquals(409, assertThrows(BizException.class, () -> tx.executeWithoutResult(status ->
                grants.save(7, Type.FLOW, "11", new ResourceGrantRequest(1, Set.of("flow:edit"))))).getCode());
        assertEquals(Set.of("flow:read"), Set.copyOf(grants.list(7).getFirst().permissions()));
    }

    @Test
    void resourceCandidatesDoNotRevealUnownedUnsharedResources() {
        jdbc.update("INSERT INTO yc_chain_draft(id, display_name, owner_component_id) VALUES (13, 'draft-flow', NULL), (14, 'private-rules-flow', 14)");
        jdbc.update("INSERT INTO yc_resource_owner(resource_type, resource_id, user_id) VALUES ('FLOW', '13', 2), ('FLOW', '14', 2)");
        var page = grants.candidates(Type.FLOW, "flow", 1, null);
        assertEquals(2, page.getTotal());
        assertEquals(List.of("11", "13"), page.getList().stream().map(ResourceView::id).toList());
        assertEquals(List.of("own-flow", "draft-flow"), page.getList().stream().map(ResourceView::name).toList());
    }

    @Test
    void disabledRoleCannotSupplyAResourceGrant() {
        tx.executeWithoutResult(status -> grants.save(7, Type.FLOW, "11", new ResourceGrantRequest(1, Set.of("flow:read"))));
        jdbc.update("UPDATE yc_role SET enabled = 0 WHERE id = 7");
        assertFalse(resources.allows(member, Type.FLOW, "11", "flow:read"));
    }

    @Test
    void forgedNestedDataOperationReferenceIsRejected() throws Exception {
        var root = new ObjectMapper().readValue("""
                {"id":"sequence","type":"THEN","children":[
                  {"id":"get-private","type":"COMPONENT","component":"dataOperation",
                   "config":{"operationCode":"private-data","operationVersion":"1"}}]}
                """, com.yicore.runtime.ir.NodeDefinition.class);
        assertEquals(403, assertThrows(BizException.class, () -> resources.requireDraft(root)).getCode());
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM yc_chain", Integer.class));
    }

    @Test
    void flowReadDoesNotAuthorizeAHiddenChainCallOrRawHttpAction() {
        assertEquals(403, assertThrows(BizException.class, () ->
                resources.requireByCode(Type.FLOW, "private-flow", "component:use")).getCode());
        assertEquals(403, assertThrows(BizException.class, () ->
                resources.requireComponent("httpRequest", java.util.Map.of("url", "https://example.com"))).getCode());
    }

    private LoginUser identity(long id, String username, AdminTokenValidator validator) {
        var user = new LoginUser(); user.setTenantId(1L); user.setUserId(id); user.setUserName(username); user.setTokenVersion(1L);
        validator.validate(user); return user;
    }
}
