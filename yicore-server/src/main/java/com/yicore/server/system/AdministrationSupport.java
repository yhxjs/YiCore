/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.system;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.exception.BizException;
import com.yicore.common.security.LoginUser;
import com.yicore.common.security.PermissionGuard;
import com.yicore.common.security.SecurityContext;
import com.yicore.common.security.TenantGuard;
import com.yicore.server.security.AdminTokenValidator;
import com.yicore.engine.security.ResourceAccessService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Collection;
import java.util.Map;

/** 低频管理写操作在同一事务内串行检查授权范围和最后管理员不变量。 */
@Component
public class AdministrationSupport {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final AdminTokenValidator identities;
    private final ResourceAccessService resources;

    public AdministrationSupport(JdbcTemplate jdbc, ObjectMapper json, AdminTokenValidator identities,
                                 ResourceAccessService resources) {
        this.jdbc = jdbc;
        this.json = json;
        this.identities = identities;
        this.resources = resources;
    }

    public void lock(String permission) {
        jdbc.queryForObject("SELECT config_value FROM yc_sys_config "
                + "WHERE config_key = 'authorization_revision' FOR UPDATE", String.class);
        identities.validate(PermissionGuard.requireUser());
        PermissionGuard.require(permission);
    }

    public void assertGrantable(Collection<String> permissions) {
        LoginUser actor = PermissionGuard.requireUser();
        if (!actor.isSuperAdmin() && !actor.getPermissions().containsAll(permissions)) {
            throw forbidden("不能授予或修改超出自身授权范围的权限");
        }
    }

    public void assertTenantPermissions(long tenantId, Collection<String> permissions) {
        if (tenantId != 1 && permissions.stream().anyMatch(p -> p.startsWith("system:tenant:") || p.startsWith("system:menu:") || p.equals("system:login:unlock"))) {
            throw forbidden("平台管理权限不能授予业务租户");
        }
    }

    public void assertRoleGrantable(long roleId) {
        TenantGuard.require(tenantOf("yc_role", roleId));
        var codes = jdbc.queryForList("SELECT role_code FROM yc_role WHERE id = ?", String.class, roleId);
        if (codes.isEmpty()) throw invalid("角色不存在");
        if ("SUPER_ADMIN".equals(codes.getFirst()) && !PermissionGuard.requireUser().isSuperAdmin()) {
            throw forbidden("只有超级管理员可以分配或修改超级管理员");
        }
        assertGrantable(jdbc.queryForList(
                "SELECT permission_code FROM yc_role_permission WHERE role_id = ?", String.class, roleId));
        assertGrantable(jdbc.queryForList(
                "SELECT permission_code FROM yc_resource_grant WHERE role_id = ?", String.class, roleId));
        if (!PermissionGuard.requireUser().isSuperAdmin()) {
            jdbc.query("SELECT resource_type, resource_id, permission_code FROM yc_resource_grant WHERE role_id = ?",
                    (org.springframework.jdbc.core.RowCallbackHandler) rs -> resources.require(
                            ResourceAccessService.Type.valueOf(rs.getString("resource_type")),
                            rs.getString("resource_id"), rs.getString("permission_code")), roleId);
        }
    }

    public void assertUserManageable(long userId) {
        TenantGuard.require(tenantOf("yc_user", userId));
        for (Long role : jdbc.queryForList(
                "SELECT role_id FROM yc_user_role WHERE user_id = ?", Long.class, userId)) {
            assertRoleGrantable(role);
        }
    }

    public void assertActiveAdministrator() {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM yc_user u
                JOIN yc_user_role ur ON ur.user_id = u.id
                JOIN yc_role r ON r.id = ur.role_id
                WHERE u.enabled = 1 AND u.del_flag = 0 AND r.enabled = 1 AND r.role_code = 'SUPER_ADMIN' AND r.tenant_id = 1 AND u.tenant_id = 1
                """, Integer.class);
        if (count == null || count == 0) throw invalid("必须保留至少一位有效的超级管理员");
        if (jdbc.queryForObject("SELECT COUNT(*) FROM yc_tenant t WHERE t.id <> 1 AND t.enabled = 1 AND EXISTS (SELECT 1 FROM yc_user u WHERE u.tenant_id = t.id) AND NOT EXISTS (SELECT 1 FROM yc_user u JOIN yc_user_role ur ON ur.user_id = u.id JOIN yc_role r ON r.id = ur.role_id AND r.tenant_id = u.tenant_id WHERE u.tenant_id = t.id AND u.enabled = 1 AND u.del_flag = 0 AND r.enabled = 1 AND r.role_code = 'TENANT_ADMIN')", Integer.class) > 0) {
            throw invalid("启用的租户必须保留至少一位有效租户管理员");
        }
    }

    public Long tenantOf(String table, long id) {
        if (!java.util.Set.of("yc_user", "yc_role").contains(table)) throw new IllegalArgumentException("Invalid tenant table");
        var ids = jdbc.queryForList("SELECT tenant_id FROM " + table + " WHERE id = ?", Long.class, id);
        if (ids.isEmpty()) throw invalid("记录不存在");
        return ids.getFirst();
    }

    public void requireEnabledTenant(long id) {
        TenantGuard.require(id);
        if (jdbc.queryForObject("SELECT COUNT(*) FROM yc_tenant WHERE id = ? AND enabled = 1", Integer.class, id) != 1) throw invalid("租户不存在或已停用");
    }

    public void changed() {
        String revision = jdbc.queryForObject("SELECT config_value FROM yc_sys_config "
                + "WHERE config_key = 'authorization_revision'", String.class);
        jdbc.update("UPDATE yc_sys_config SET config_value = ? WHERE config_key = 'authorization_revision'",
                Long.toString(Math.addExact(Long.parseLong(revision), 1)));
        // All permission reads are authoritative; this also fences an already-read local request.
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    identities.invalidateAll();
                }
            });
        } else {
            identities.invalidateAll();
        }
    }

    public void audit(String action, String type, Object id, Map<String, ?> details) {
        audit(action, type, id, details, auditTenant(type, id));
    }

    /** 删除前固定资源归属；操作者身份与审计所属租户分别记录。 */
    public void audit(String action, String type, Object id, Map<String, ?> details, long tenantId) {
        TenantGuard.require(tenantId);
        try {
            jdbc.update("""
                    INSERT INTO yc_audit_log(actor_id, actor_name, action_code, resource_type,
                                             resource_id, detail_json, tenant_id)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """, SecurityContext.currentUserId(), SecurityContext.currentUsernameOrSystem(),
                    action, type, String.valueOf(id), json.writeValueAsString(details), tenantId);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("审计信息无法序列化", e);
        }
    }

    private Long auditTenant(String type, Object id) {
        return switch (type) {
            case "USER" -> tenantOf("yc_user", Long.parseLong(String.valueOf(id)));
            case "ROLE" -> tenantOf("yc_role", Long.parseLong(String.valueOf(id)));
            case "TENANT" -> Long.parseLong(String.valueOf(id));
            case "MENU" -> 1L;
            default -> java.util.Objects.requireNonNull(
                    resources.tenantId(ResourceAccessService.Type.valueOf(type), id), "Audit resource tenant is required");
        };
    }

    public static void expectRevision(int affected) {
        if (affected != 1) throw new BizException(BizException.CONFLICT, "记录已修改或删除，请刷新后重试");
    }

    public static BizException invalid(String message) {
        return new BizException(BizException.BAD_REQUEST, message);
    }

    public static BizException forbidden(String message) {
        return new BizException(BizException.FORBIDDEN, message);
    }
}
