/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.system;

import com.yicore.common.security.PermissionGuard;
import com.yicore.common.security.TenantGuard;
import com.yicore.common.web.PageResult;
import com.yicore.engine.security.ResourceAccessService;
import jakarta.validation.constraints.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;
import static com.yicore.server.system.AdministrationSupport.*;

@Service
public class TenantManagementService {
    private final JdbcTemplate jdbc;
    private final AdministrationSupport administration;
    public TenantManagementService(JdbcTemplate jdbc, AdministrationSupport administration) {
        this.jdbc = jdbc; this.administration = administration;
    }
    public record Tenant(String id, String code, String name, String description, boolean enabled, int revision, long userCount) { }
    public record Save(@NotBlank @Pattern(regexp = "[A-Za-z][A-Za-z0-9_-]{1,63}") String code,
                       @NotBlank @Size(max = 128) String name, @NotNull @Size(max = 512) String description,
                       boolean enabled, @Positive Integer revision) { }
    public record Assignment(@NotNull @Positive Long tenantId, @NotNull @Positive Long expectedTenantId) { }
    public record Resource(String id, String name, String type, String tenantId, String tenantName) { }

    public List<Tenant> list() {
        PermissionGuard.requireAny("system:tenant:read", "system:user:read", "system:role:read", "system:resource:grant");
        var actor = PermissionGuard.requireUser();
        return jdbc.query("SELECT t.*, (SELECT COUNT(*) FROM yc_user u WHERE u.tenant_id = t.id AND u.del_flag = 0) AS user_count FROM yc_tenant t WHERE (? = TRUE OR t.id = ?) ORDER BY t.id",
                (r, i) -> new Tenant(r.getString("id"), r.getString("tenant_code"), r.getString("tenant_name"), r.getString("description"), r.getBoolean("enabled"), r.getInt("revision"), r.getLong("user_count")), actor.isSuperAdmin(), actor.getTenantId());
    }

    @Transactional
    public String save(Long id, Save request) {
        administration.lock("system:tenant:manage"); TenantGuard.requirePlatform();
        if (id != null && id == 1) throw invalid("平台空间不可修改或停用");
        try {
            if (id == null) {
                jdbc.update("INSERT INTO yc_tenant(tenant_code, tenant_name, description, enabled) VALUES (?, ?, ?, ?)", request.code(), request.name().trim(), request.description(), request.enabled());
                id = jdbc.queryForObject("SELECT id FROM yc_tenant WHERE tenant_code = ?", Long.class, request.code());
                seedRoles(id);
            } else {
                expectRevision(jdbc.update("UPDATE yc_tenant SET tenant_name = ?, description = ?, enabled = ?, revision = revision + 1, update_time = CURRENT_TIMESTAMP WHERE id = ? AND revision = ? AND tenant_code = ?",
                        request.name().trim(), request.description(), request.enabled(), id, request.revision(), request.code()));
                jdbc.update("UPDATE yc_user SET token_version = token_version + 1, authz_revision = authz_revision + 1 WHERE tenant_id = ?", id);
            }
        } catch (DuplicateKeyException duplicate) { throw invalid("租户编码已存在"); }
        administration.assertActiveAdministrator();
        administration.audit("tenant:save", "TENANT", id, Map.of("code", request.code(), "enabled", request.enabled()));
        administration.changed(); return id.toString();
    }

    private void seedRoles(long tenant) {
        jdbc.update("INSERT INTO yc_role(tenant_id, role_code, role_name, description) VALUES (?, 'TENANT_ADMIN', '租户管理员', '管理本租户用户、角色、资源与运行')", tenant);
        Long admin = jdbc.queryForObject("SELECT id FROM yc_role WHERE tenant_id = ? AND role_code = 'TENANT_ADMIN'", Long.class, tenant);
        jdbc.update("INSERT INTO yc_role_permission(role_id, permission_code) SELECT ?, permission_code FROM yc_permission WHERE permission_code NOT LIKE 'system:tenant:%' AND permission_code NOT LIKE 'system:menu:%' AND permission_code <> 'system:login:unlock'", admin);
        for (String code : List.of("DEVELOPER", "BUSINESS", "OPERATOR", "VIEWER")) {
            jdbc.update("INSERT INTO yc_role(tenant_id, role_code, role_name, description) SELECT ?, role_code, role_name, description FROM yc_role WHERE tenant_id = 1 AND role_code = ?", tenant, code);
            jdbc.update("INSERT INTO yc_role_permission(role_id, permission_code) SELECT dst.id, p.permission_code FROM yc_role src JOIN yc_role_permission p ON p.role_id = src.id JOIN yc_role dst ON dst.role_code = src.role_code AND dst.tenant_id = ? WHERE src.tenant_id = 1 AND src.role_code = ? AND p.permission_code NOT LIKE 'system:tenant:%' AND p.permission_code NOT LIKE 'system:menu:%' AND p.permission_code <> 'system:login:unlock'", tenant, code);
        }
    }

    public PageResult<Resource> resources(ResourceAccessService.Type type, Long tenantId, String keyword, int current) {
        TenantGuard.requirePlatform();
        String table = type == ResourceAccessService.Type.FLOW ? "yc_chain_draft" : type.table();
        String name = type == ResourceAccessService.Type.FLOW ? "display_name" : type.nameColumn();
        var args = new ArrayList<Object>(); args.add(keyword == null ? "" : keyword.trim());
        String where = " FROM " + table + " x JOIN yc_tenant t ON t.id = x.tenant_id WHERE LOCATE(?, x." + name + ") > 0";
        if (type != ResourceAccessService.Type.FLOW) where += " AND x.del_flag = '0'";
        else where += " AND x.owner_component_id IS NULL";
        if (tenantId != null) { where += " AND x.tenant_id = ?"; args.add(tenantId); }
        long total = jdbc.queryForObject("SELECT COUNT(*)" + where, Long.class, args.toArray());
        int page = Math.max(1, current); args.add((long) (page - 1) * 30);
        var rows = jdbc.query("SELECT x.id, x." + name + ", x.tenant_id, t.tenant_name" + where + " ORDER BY x.id DESC LIMIT 30 OFFSET ?",
                (r, i) -> new Resource(r.getString(1), r.getString(2), type.name(), r.getString(3), r.getString(4)), args.toArray());
        return PageResult.of(rows, total, page, 30);
    }

    @Transactional
    public void assign(ResourceAccessService.Type type, long id, Assignment request) {
        administration.lock("system:tenant:manage"); TenantGuard.requirePlatform();
        administration.requireEnabledTenant(request.tenantId());
        try {
            for (Long tenant : new TreeSet<>(List.of(request.expectedTenantId(), request.tenantId()))) {
                jdbc.queryForObject("SELECT id FROM yc_tenant WHERE id = ? FOR UPDATE NOWAIT", Long.class, tenant);
            }
        } catch (org.springframework.dao.DataAccessException failure) {
            if (failure instanceof org.springframework.dao.PessimisticLockingFailureException
                    || failure.getMostSpecificCause() instanceof java.sql.SQLException sql && sql.getErrorCode() == 3572)
                throw invalid("租户仍有执行中的请求，请完成后调整归属");
            throw failure;
        }
        String table = type == ResourceAccessService.Type.FLOW ? "yc_chain_draft" : type.table();
        if (type == ResourceAccessService.Type.FLOW && jdbc.queryForObject("SELECT COUNT(*) FROM yc_chain_draft WHERE id = ? AND owner_component_id IS NOT NULL", Long.class, id) > 0)
            throw invalid("组件内部规则随组件管理，请调整组件归属");
        var tenants = jdbc.queryForList("SELECT tenant_id FROM " + table + " WHERE id = ? FOR UPDATE", Long.class, id);
        if (tenants.isEmpty() || !Objects.equals(tenants.getFirst(), request.expectedTenantId())) throw invalid("数据归属已变化，请刷新后重试");
        if (Objects.equals(request.tenantId(), request.expectedTenantId())) return;
        // The draft and its releases keep one owner; historical executions retain their original tenant.
        if (type == ResourceAccessService.Type.FLOW &&  !jdbc.queryForList("SELECT exec_id FROM yc_execution_job WHERE chain_name = (SELECT chain_code FROM yc_chain_draft WHERE id = ?) AND status IN ('QUEUED', 'RUNNING') FOR UPDATE", Long.class, id).isEmpty()) throw invalid("流程仍有排队或运行任务，请完成后调整归属");
        jdbc.update("UPDATE " + table + " SET tenant_id = ? WHERE id = ?", request.tenantId(), id);
        if (type == ResourceAccessService.Type.FLOW) jdbc.update("UPDATE yc_chain SET tenant_id = ? WHERE id = ?", request.tenantId(), id);
        if (type == ResourceAccessService.Type.COMPONENT) {
            jdbc.update("UPDATE yc_chain_draft SET tenant_id = ? WHERE owner_component_id = ?", request.tenantId(), id);
            jdbc.update("UPDATE yc_chain c JOIN yc_chain_draft d ON d.id = c.id SET c.tenant_id = ? WHERE d.owner_component_id = ?", request.tenantId(), id);
        }
        if (type == ResourceAccessService.Type.FLOW) jdbc.update("DELETE FROM yc_consumer_flow_grant WHERE chain_id = ?", id);
        if (type == ResourceAccessService.Type.CONSUMER) jdbc.update("DELETE FROM yc_consumer_flow_grant WHERE consumer_id = ?", id);
        jdbc.update("DELETE FROM yc_resource_grant WHERE resource_type = ? AND resource_id = ?", type.name(), Long.toString(id));
        jdbc.update("DELETE FROM yc_resource_owner WHERE resource_type = ? AND resource_id = ?", type.name(), Long.toString(id));
        administration.audit("tenant:assign", type.name(), id, Map.of("fromTenantId", request.expectedTenantId(), "tenantId", request.tenantId()));
        administration.changed();
    }
}
