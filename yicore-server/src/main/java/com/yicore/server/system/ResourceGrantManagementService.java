/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.system;

import com.yicore.common.security.PermissionGuard;
import com.yicore.common.web.PageResult;
import com.yicore.engine.security.ResourceAccessService;
import com.yicore.engine.security.ResourceAccessService.Type;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.yicore.server.system.AdministrationSupport.*;
import static com.yicore.server.system.SystemModels.*;

@Service
public class ResourceGrantManagementService {
    private final JdbcTemplate jdbc;
    private final AdministrationSupport administration;
    private final ResourceAccessService resources;

    public ResourceGrantManagementService(JdbcTemplate jdbc, AdministrationSupport administration,
                                          ResourceAccessService resources) {
        this.jdbc = jdbc; this.administration = administration; this.resources = resources;
    }

    public List<ResourceGrantView> list(long roleId) {
        PermissionGuard.require("system:resource:grant");
        administration.assertRoleGrantable(roleId);
        Map<String, ResourceGrantView> grants = new LinkedHashMap<>();
        jdbc.query("SELECT * FROM yc_resource_grant WHERE role_id = ? ORDER BY resource_type, resource_id, permission_code",
                (org.springframework.jdbc.core.RowCallbackHandler) rs -> {
                    String type = rs.getString("resource_type"), id = rs.getString("resource_id");
                    var view = grants.computeIfAbsent(type + ":" + id,
                            ignored -> new ResourceGrantView(type, id, new ArrayList<>()));
                    view.permissions().add(rs.getString("permission_code"));
                }, roleId);
        return List.copyOf(grants.values());
    }

    public PageResult<ResourceView> candidates(Type type, String keyword, int current, Long tenantId) {
        PermissionGuard.require("system:resource:grant");
        var actor = PermissionGuard.requireUser();
        int page = Math.max(1, current);
        List<Object> params = new ArrayList<>();
        params.add(keyword == null ? "" : keyword.trim());
        String table = type == Type.FLOW ? """
                (SELECT d.id, d.display_name AS chain_name, '0' AS del_flag, d.tenant_id
                   FROM yc_chain_draft d WHERE d.owner_component_id IS NULL)
                """ : type.table();
        String filter = " FROM " + table + " x WHERE x.del_flag = '0' AND LOCATE(?, x." + type.nameColumn() + ") > 0";
        if (!actor.isSuperAdmin() || tenantId != null) {
            filter += " AND x.tenant_id = ?"; params.add(com.yicore.common.security.TenantGuard.assignment(tenantId));
        }
        if (!actor.isSuperAdmin() && !actor.isTenantAdmin()) {
            filter += " AND (EXISTS (SELECT 1 FROM yc_resource_owner o WHERE o.resource_type = ? "
                    + "AND o.resource_id = CONCAT('', x.id) AND o.user_id = ?) "
                    + "OR EXISTS (SELECT 1 FROM yc_resource_grant g JOIN yc_user_role ur ON ur.role_id = g.role_id "
                    + "JOIN yc_role r ON r.id = g.role_id AND r.enabled = 1 "
                    + "WHERE g.resource_type = ? AND g.resource_id = CONCAT('', x.id) AND ur.user_id = ?))";
            params.addAll(List.of(type.name(), actor.getUserId(), type.name(), actor.getUserId()));
        }
        long total = jdbc.queryForObject("SELECT COUNT(*)" + filter, Long.class, params.toArray());
        params.add(50); params.add((long) (page - 1) * 50);
        var rows = jdbc.query("SELECT x.id, x." + type.nameColumn() + filter + " ORDER BY x.id LIMIT ? OFFSET ?",
                (rs, row) -> new ResourceView(rs.getString(1), rs.getString(2), type.name()), params.toArray());
        return PageResult.of(rows, total, page, 50);
    }

    @Transactional
    public void save(long roleId, Type type, String id, ResourceGrantRequest request) {
        administration.lock("system:resource:grant");
        administration.assertRoleGrantable(roleId);
        if (!id.matches("[1-9][0-9]{0,18}") || !resources.exists(type, id)) throw invalid("资源不存在");
        long tenant = administration.tenantOf("yc_role", roleId);
        if (!Long.valueOf(tenant).equals(resources.tenantId(type, id))) throw forbidden("角色与资源必须属于同一租户");
        Set<String> rolePermissions = Set.copyOf(jdbc.queryForList(
                "SELECT permission_code FROM yc_role_permission WHERE role_id = ?", String.class, roleId));
        if (!rolePermissions.containsAll(request.permissions())) throw invalid("请先为角色配置对应操作权限");
        administration.assertGrantable(request.permissions());
        for (String permission : request.permissions()) {
            if (!type.accepts(permission)) throw invalid("权限与资源类型不匹配");
            resources.require(type, id, permission);
        }
        // 删除或替换授权同样要求具有原授权范围，不能借空集合绕过管理边界。
        for (String old : jdbc.queryForList("SELECT permission_code FROM yc_resource_grant "
                + "WHERE role_id = ? AND resource_type = ? AND resource_id = ?", String.class, roleId, type.name(), id)) {
            resources.require(type, id, old);
        }
        expectRevision(jdbc.update("UPDATE yc_role SET revision = revision + 1, update_time = CURRENT_TIMESTAMP "
                + "WHERE id = ? AND revision = ?", roleId, request.revision()));
        jdbc.update("DELETE FROM yc_resource_grant WHERE role_id = ? AND resource_type = ? AND resource_id = ?",
                roleId, type.name(), id);
        for (String code : request.permissions()) {
            jdbc.update("INSERT INTO yc_resource_grant(role_id, resource_type, resource_id, permission_code) VALUES (?, ?, ?, ?)",
                    roleId, type.name(), id, code);
        }
        jdbc.update("UPDATE yc_user SET authz_revision = authz_revision + 1 WHERE id IN "
                + "(SELECT user_id FROM yc_user_role WHERE role_id = ?)", roleId);
        administration.audit("resource:grant", type.name(), id,
                Map.of("roleId", String.valueOf(roleId), "permissions", request.permissions()), tenant);
        administration.changed();
    }
}
