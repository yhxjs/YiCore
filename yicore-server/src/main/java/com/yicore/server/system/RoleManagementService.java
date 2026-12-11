/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.system;

import com.yicore.common.security.PermissionGuard;
import com.yicore.common.security.TenantGuard;
import com.yicore.common.web.PageQuery;
import com.yicore.common.web.PageResult;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Collections;

import static com.yicore.server.system.AdministrationSupport.*;
import static com.yicore.server.system.SystemModels.*;

@Service
public class RoleManagementService {
    private final JdbcTemplate jdbc;
    private final AdministrationSupport administration;

    public RoleManagementService(JdbcTemplate jdbc, AdministrationSupport administration) {
        this.jdbc = jdbc;
        this.administration = administration;
    }

    @Transactional(readOnly = true)
    public PageResult<RoleView> list(Long tenantId, String keyword, int current, int size, String ids) {
        PermissionGuard.requireAny("system:role:read", "system:user:read", "system:resource:grant");
        var actor = PermissionGuard.requireUser();
        int page = PageQuery.normalizeCurrent(current), limit = PageQuery.normalizeSize(size);
        String query = keyword == null ? "" : keyword.trim();
        if (query.length() > 128) throw invalid("角色搜索关键词不能超过 128 个字符");
        var args = new ArrayList<Object>(List.of(query, query));
        String filter = " FROM yc_role WHERE (LOCATE(?, role_code) > 0 OR LOCATE(?, role_name) > 0)";
        if (!actor.isSuperAdmin() || tenantId != null) {
            filter += " AND tenant_id = ?";
            args.add(TenantGuard.assignment(tenantId));
        }
        if (ids != null) {
            if (ids.length() > 2000) throw invalid("最多查询 100 个角色标识");
            String[] values = ids.split(",", -1);
            if (values.length > 100) throw invalid("最多查询 100 个角色标识");
            for (String value : values) {
                if (!value.matches("[1-9][0-9]{0,18}")) throw invalid("角色标识无效");
                try { args.add(Long.parseLong(value)); }
                catch (NumberFormatException invalidId) { throw invalid("角色标识无效"); }
            }
            filter += " AND id IN (" + String.join(",", Collections.nCopies(values.length, "?")) + ")";
        }
        long total = jdbc.queryForObject("SELECT COUNT(*)" + filter, Long.class, args.toArray());
        args.add(limit); args.add((long) (page - 1) * limit);
        var rows = jdbc.query("SELECT *" + filter + " ORDER BY id LIMIT ? OFFSET ?", (rs, row) -> new RoleView(
                rs.getString("id"), rs.getString("role_code"), rs.getString("role_name"),
                rs.getString("description"), rs.getBoolean("enabled"), rs.getInt("revision"),
                List.of(), rs.getString("tenant_id")), args.toArray());
        var permissions = new HashMap<String, List<String>>();
        if (!rows.isEmpty()) {
            jdbc.query("SELECT role_id, permission_code FROM yc_role_permission WHERE role_id IN ("
                            + String.join(",", Collections.nCopies(rows.size(), "?")) + ") ORDER BY permission_code",
                    (org.springframework.jdbc.core.RowCallbackHandler) rs -> permissions
                            .computeIfAbsent(rs.getString("role_id"), ignored -> new ArrayList<>())
                            .add(rs.getString("permission_code")), rows.stream().map(r -> Long.valueOf(r.id())).toArray());
        }
        return PageResult.of(rows.stream().map(r -> new RoleView(r.id(), r.code(), r.name(), r.description(),
                r.enabled(), r.revision(), List.copyOf(permissions.getOrDefault(r.id(), List.of())), r.tenantId()))
                .toList(), total, page, limit);
    }

    public List<PermissionView> permissions() {
        PermissionGuard.requireAny("system:role:read", "system:menu:read", "system:resource:grant");
        return jdbc.query("SELECT * FROM yc_permission ORDER BY category, permission_code",
                (rs, row) -> new PermissionView(rs.getString("permission_code"),
                        rs.getString("permission_name"), rs.getString("category")));
    }

    @Transactional
    public String save(Long id, RoleRequest request) {
        administration.lock("system:role:manage");
        long tenant = id == null ? TenantGuard.assignment(request.tenantId()) : administration.tenantOf("yc_role", id);
        administration.requireEnabledTenant(tenant);
        if (request.tenantId() != null && request.tenantId() != tenant) throw forbidden("角色所属租户不可修改");
        if (java.util.Set.of("SUPER_ADMIN", "TENANT_ADMIN").contains(request.code())) throw invalid("管理员内置角色定义不可修改");
        if (id != null) {
            administration.assertRoleGrantable(id);
            String code = jdbc.queryForObject("SELECT role_code FROM yc_role WHERE id = ?", String.class, id);
            if ("SUPER_ADMIN".equals(code) || !request.code().equals(code)) {
                throw invalid("角色编码创建后不可修改");
            }
        }
        Set<String> known = Set.copyOf(jdbc.queryForList(
                "SELECT permission_code FROM yc_permission", String.class));
        if (!known.containsAll(request.permissions())) throw invalid("包含未注册的权限码");
        administration.assertGrantable(request.permissions());
        administration.assertTenantPermissions(tenant, request.permissions());
        if (id == null) {
            try {
                jdbc.update("INSERT INTO yc_role(role_code, role_name, description, enabled, tenant_id) VALUES (?, ?, ?, ?, ?)",
                        request.code(), request.name().trim(), request.description(), request.enabled() ? 1 : 0, tenant);
            } catch (DuplicateKeyException e) {
                throw invalid("角色编码已存在");
            }
            id = jdbc.queryForObject("SELECT id FROM yc_role WHERE role_code = ? AND tenant_id = ?", Long.class, request.code(), tenant);
        } else {
            expectRevision(jdbc.update("""
                    UPDATE yc_role SET role_name = ?, description = ?, enabled = ?, revision = revision + 1,
                        update_time = CURRENT_TIMESTAMP WHERE id = ? AND revision = ?
                    """, request.name().trim(), request.description(), request.enabled() ? 1 : 0,
                    id, request.revision()));
        }
        jdbc.update("DELETE FROM yc_role_permission WHERE role_id = ?", id);
        for (String code : request.permissions()) {
            jdbc.update("INSERT INTO yc_role_permission(role_id, permission_code) VALUES (?, ?)", id, code);
        }
        jdbc.update("UPDATE yc_user SET authz_revision = authz_revision + 1 WHERE id IN "
                + "(SELECT user_id FROM yc_user_role WHERE role_id = ?)", id);
        administration.assertActiveAdministrator();
        administration.audit("role:save", "ROLE", id,
                Map.of("code", request.code(), "permissions", request.permissions(), "enabled", request.enabled()));
        administration.changed();
        return String.valueOf(id);
    }

    @Transactional
    public void delete(long id, int revision) {
        administration.lock("system:role:manage");
        administration.assertRoleGrantable(id);
        long tenant = administration.tenantOf("yc_role", id);
        String code = jdbc.queryForObject("SELECT role_code FROM yc_role WHERE id = ?", String.class, id);
        if (java.util.Set.of("SUPER_ADMIN", "TENANT_ADMIN").contains(code)) throw invalid("管理员内置角色不可删除");
        Integer assigned = jdbc.queryForObject(
                "SELECT COUNT(*) FROM yc_user_role WHERE role_id = ?", Integer.class, id);
        if (assigned != null && assigned > 0) throw invalid("角色仍关联用户，请先调整用户角色");
        expectRevision(jdbc.update("DELETE FROM yc_role WHERE id = ? AND revision = ?", id, revision));
        administration.audit("role:delete", "ROLE", id, Map.of(), tenant);
        administration.changed();
    }
}
