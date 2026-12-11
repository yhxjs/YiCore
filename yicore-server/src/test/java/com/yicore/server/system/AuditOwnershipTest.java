/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.system;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.exception.BizException;
import com.yicore.common.security.LoginUser;
import com.yicore.common.security.SecurityContext;
import com.yicore.engine.component.ComponentLifecycleService;
import com.yicore.engine.flow.FlowDraftService;
import com.yicore.engine.flow.FlowModels;
import com.yicore.engine.flow.FlowPreviewService;
import com.yicore.engine.flow.FlowSimulation;
import com.yicore.engine.security.ResourceAccessService;
import com.yicore.engine.security.TenantExecutionLeases;
import com.yicore.server.security.AdminTokenValidator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AuditOwnershipTest {
    private JdbcTemplate jdbc;
    private TransactionTemplate tx;
    private ResourceAccessService access;
    private RoleManagementService roles;
    private ResourceGrantManagementService grants;

    @BeforeEach
    void setup() {
        jdbc = SystemTestDatabase.create();
        jdbc.execute("CREATE TABLE yc_component(id BIGINT PRIMARY KEY, tenant_id BIGINT)");
        jdbc.execute("CREATE TABLE yc_component_version(component_id BIGINT, version_no INT, status VARCHAR(16))");
        jdbc.update("INSERT INTO yc_component VALUES (100, 2)");
        jdbc.update("INSERT INTO yc_component_version VALUES (100, 1, 'PUBLISHED')");
        jdbc.update("INSERT INTO yc_tenant(id, tenant_code, tenant_name) VALUES (2, 'OTHER', 'Other')");
        jdbc.update("INSERT INTO yc_user(id, username, password_hash, must_change_password) VALUES (1, 'admin', 'unused', 0)");
        jdbc.update("INSERT INTO yc_user_role VALUES (1, 1)");
        jdbc.update("INSERT INTO yc_role(id, tenant_id, role_code, role_name) VALUES (100, 2, 'CUSTOM', 'Custom')");
        jdbc.update("INSERT INTO yc_role_permission VALUES (100, 'flow:read')");
        jdbc.execute("CREATE TABLE yc_chain(id BIGINT PRIMARY KEY, tenant_id BIGINT, del_flag CHAR DEFAULT '0')");
        jdbc.execute("CREATE TABLE yc_chain_draft(id BIGINT PRIMARY KEY, tenant_id BIGINT, owner_component_id BIGINT)");
        jdbc.update("INSERT INTO yc_chain VALUES (200, 2, '0')");
        jdbc.update("INSERT INTO yc_chain_draft VALUES (200, 2, NULL)");
        var identity = new LoginUser();
        identity.setUserId(1L); identity.setUserName("admin"); identity.setTokenVersion(1L);
        var validator = new AdminTokenValidator(jdbc);
        validator.validate(identity); SecurityContext.set(identity);
        access = new ResourceAccessService(jdbc, mock(TenantExecutionLeases.class));
        var support = new AdministrationSupport(jdbc, new ObjectMapper(), validator, access);
        roles = new RoleManagementService(jdbc, support);
        grants = new ResourceGrantManagementService(jdbc, support, access);
        tx = new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
    }

    @AfterEach
    void clear() { SecurityContext.clear(); }

    @Test
    void roleDeletionRetainsTheDeletedRolesTenant() {
        tx.executeWithoutResult(status -> roles.delete(100, 1));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM yc_role WHERE id = 100", Integer.class));
        assertEquals(2L, jdbc.queryForObject("SELECT tenant_id FROM yc_audit_log WHERE action_code = 'role:delete'", Long.class));
        assertEquals(1L, jdbc.queryForObject("SELECT actor_id FROM yc_audit_log WHERE action_code = 'role:delete'", Long.class));
    }

    @Test
    void grantsAndRevocationsBelongToTheResourceTenant() {
        tx.executeWithoutResult(status -> grants.save(100, ResourceAccessService.Type.FLOW, "200",
                new SystemModels.ResourceGrantRequest(1, Set.of("flow:read"))));
        tx.executeWithoutResult(status -> grants.save(100, ResourceAccessService.Type.FLOW, "200",
                new SystemModels.ResourceGrantRequest(2, Set.of())));
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM yc_audit_log WHERE action_code = 'resource:grant' AND tenant_id = 2 AND actor_id = 1", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM yc_audit_log WHERE tenant_id <> 2", Integer.class));
    }

    @Test
    void failedAuditRollsBackDeletionAndGrantChanges() {
        jdbc.execute("ALTER TABLE yc_audit_log ADD CONSTRAINT reject_target_audit CHECK (tenant_id <> 2)");
        assertThrows(RuntimeException.class, () -> tx.executeWithoutResult(status -> roles.delete(100, 1)));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM yc_role WHERE id = 100", Integer.class));
        assertThrows(RuntimeException.class, () -> tx.executeWithoutResult(status -> grants.save(100, ResourceAccessService.Type.FLOW, "200",
                new SystemModels.ResourceGrantRequest(1, Set.of("flow:read")))));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM yc_resource_grant WHERE role_id = 100", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT revision FROM yc_role WHERE id = 100", Integer.class));
    }

    @Test
    void crossTenantComponentStatusAuditFollowsTheComponentAndRollsBackOnAuditFailure() {
        var lifecycle = new ComponentLifecycleService(jdbc, access, new ObjectMapper());
        tx.executeWithoutResult(status -> lifecycle.change(100, 1,
                new ComponentLifecycleService.Change("PUBLISHED", "RETIRED", "retire test version")));

        assertAuditOwnership("component:status");
        assertEquals("RETIRED", jdbc.queryForObject("SELECT status FROM yc_component_version", String.class));
        jdbc.execute("ALTER TABLE yc_audit_log ADD CONSTRAINT reject_next_audit CHECK (action_code <> 'component:status' OR id = 1)");
        assertThrows(RuntimeException.class, () -> tx.executeWithoutResult(status -> lifecycle.change(100, 1,
                new ComponentLifecycleService.Change("RETIRED", "REVOKED", "revoke test version"))));
        assertEquals("RETIRED", jdbc.queryForObject("SELECT status FROM yc_component_version", String.class));
    }

    @Test
    void crossTenantPreviewAuditFollowsTheFlowAndOtherTenantsCannotPreviewIt() {
        var drafts = mock(FlowDraftService.class);
        var simulation = mock(FlowSimulation.class);
        var request = new FlowModels.PreviewRequest(1, "hash", Map.of(), Map.of());
        var result = new FlowModels.PreviewResult("preview-id", true, 1, Map.of(), List.of(), Map.of());
        when(drafts.get(200)).thenReturn(new FlowModels.Draft("200", "demo", "Demo", 1, "hash", null,
                List.of(), null, null, Set.of()));
        when(simulation.run(isNull(), eq("demo"), eq("Demo"), eq(request), eq(true))).thenReturn(result);
        var preview = new FlowPreviewService(drafts, simulation, access, new ObjectMapper(), jdbc);

        assertSame(result, preview.preview(200, request));
        assertAuditOwnership("flow:preview");
        var actor = SecurityContext.get();
        actor.setSuperAdmin(false); actor.setTenantAdmin(true); actor.setPermissions(Set.of("flow:debug"));
        assertEquals(403, assertThrows(BizException.class, () -> preview.preview(200, request)).getCode());
        verify(drafts, times(1)).get(200);
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM yc_audit_log", Integer.class));
    }

    private void assertAuditOwnership(String action) {
        var audit = jdbc.queryForMap("SELECT tenant_id, actor_id, actor_name FROM yc_audit_log WHERE action_code = ?", action);
        assertEquals(2L, ((Number) audit.get("tenant_id")).longValue());
        assertEquals(1L, ((Number) audit.get("actor_id")).longValue());
        assertEquals("admin", audit.get("actor_name"));
    }
}
