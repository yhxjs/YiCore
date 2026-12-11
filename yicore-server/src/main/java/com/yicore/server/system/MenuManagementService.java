/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.system;

import com.yicore.common.security.LoginUser;
import com.yicore.common.security.PermissionGuard;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static com.yicore.server.system.AdministrationSupport.*;
import static com.yicore.server.system.SystemModels.*;

@Service
public class MenuManagementService {
    private static final Map<String, String> COMPONENTS = Map.ofEntries(
            Map.entry("SystemTenants", "system:tenant:read"),
            Map.entry("EngineComponents", "component:read"),
            Map.entry("EngineFlows", "flow:read"),
            Map.entry("EngineConnections", "connection:read"),
            Map.entry("EngineDataOperations", "datasource:read"),
            Map.entry("EngineDebug", "flow:execute"),
            Map.entry("EngineScript", "script:read"),
            Map.entry("EngineTrace", "trace:read"), Map.entry("EngineMetrics", "metrics:read"),
            Map.entry("EngineInteractionConfig", "interaction:read"), Map.entry("SystemUsers", "system:user:read"),
            Map.entry("SystemRoles", "system:role:read"), Map.entry("SystemMenus", "system:menu:read"),
            Map.entry("SystemGrants", "system:resource:grant"), Map.entry("SystemAudit", "system:audit:read"));
    private final JdbcTemplate jdbc;
    private final AdministrationSupport administration;

    public MenuManagementService(JdbcTemplate jdbc, AdministrationSupport administration) {
        this.jdbc = jdbc;
        this.administration = administration;
    }

    public List<MenuView> list() {
        PermissionGuard.require("system:menu:read");
        return tree(rows(), null, null);
    }

    public List<MenuView> authorized(LoginUser user) {
        return user.isMustChangePassword() ? List.of() : tree(rows(), null, user);
    }

    public List<MenuView> permissionMenus() {
        PermissionGuard.require("system:role:read");
        return tree(rows(), null, null);
    }

    @Transactional
    public String save(Long id, MenuRequest request) {
        administration.lock("system:menu:manage");
        com.yicore.common.security.TenantGuard.requirePlatform();
        validate(id, request);
        if (id == null) {
            try {
                jdbc.update("""
                        INSERT INTO yc_menu(parent_id, menu_code, menu_name, menu_type, component_key,
                                            icon, sort_order, visible, enabled, permission_code)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """, request.parentId(), request.code(), request.name().trim(), request.type(),
                        blankToNull(request.componentKey()), request.icon(), request.order(),
                        request.visible() ? 1 : 0, request.enabled() ? 1 : 0, blankToNull(request.permission()));
            } catch (DuplicateKeyException e) {
                throw invalid("菜单编码已存在");
            }
            id = jdbc.queryForObject("SELECT id FROM yc_menu WHERE menu_code = ?", Long.class, request.code());
        } else {
            try {
                expectRevision(jdbc.update("""
                        UPDATE yc_menu SET parent_id = ?, menu_code = ?, menu_name = ?, menu_type = ?,
                            component_key = ?, icon = ?, sort_order = ?, visible = ?, enabled = ?,
                            permission_code = ?, revision = revision + 1 WHERE id = ? AND revision = ?
                        """, request.parentId(), request.code(), request.name().trim(), request.type(),
                        blankToNull(request.componentKey()), request.icon(), request.order(),
                        request.visible() ? 1 : 0, request.enabled() ? 1 : 0, blankToNull(request.permission()),
                        id, request.revision()));
            } catch (DuplicateKeyException e) {
                throw invalid("菜单编码已存在");
            }
        }
        administration.audit("menu:save", "MENU", id,
                Map.of("code", request.code(), "enabled", request.enabled(), "visible", request.visible()));
        administration.changed();
        return String.valueOf(id);
    }

    @Transactional
    public void delete(long id, int revision) {
        administration.lock("system:menu:manage");
        com.yicore.common.security.TenantGuard.requirePlatform();
        Integer children = jdbc.queryForObject("SELECT COUNT(*) FROM yc_menu WHERE parent_id = ?", Integer.class, id);
        if (children != null && children > 0) throw invalid("请先删除或移动子菜单");
        expectRevision(jdbc.update("DELETE FROM yc_menu WHERE id = ? AND revision = ?", id, revision));
        administration.audit("menu:delete", "MENU", id, Map.of());
        administration.changed();
    }

    private void validate(Long id, MenuRequest request) {
        String permission = blankToNull(request.permission());
        String component = blankToNull(request.componentKey());
        if (!Set.of("DIRECTORY", "PAGE", "ACTION").contains(request.type())) throw invalid("菜单类型无效");
        if ("PAGE".equals(request.type())) {
            if (!COMPONENTS.containsKey(component == null ? "" : component)) throw invalid("请选择已注册的页面");
            if (!Objects.equals(COMPONENTS.get(component), permission)) throw invalid("页面权限必须与注册权限一致");
        }
        if (!"PAGE".equals(request.type()) && component != null) throw invalid("目录与操作项不能指定页面");
        if (!"DIRECTORY".equals(request.type()) && permission == null) throw invalid("页面和操作项必须绑定权限");
        if (permission != null) {
            Integer count = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM yc_permission WHERE permission_code = ?", Integer.class, permission);
            if (count == null || count != 1) throw invalid("权限码未注册");
        }
        List<MenuView> all = rows();
        if (id != null && all.stream().anyMatch(m -> Objects.equals(m.parentId(), id.toString()))) {
            boolean invalidChild = all.stream().filter(m -> Objects.equals(m.parentId(), id.toString()))
                    .anyMatch(m -> "ACTION".equals(request.type())
                            || "PAGE".equals(request.type()) && !"ACTION".equals(m.type()));
            if (invalidChild) throw invalid("菜单类型不允许保留当前子菜单");
        }
        Long parentId = request.parentId();
        Set<Long> visited = new HashSet<>();
        if (id != null) visited.add(id);
        boolean direct = true;
        while (parentId != null) {
            if (!visited.add(parentId) || visited.size() > 32) throw invalid("菜单层级存在循环或超过上限");
            String wanted = parentId.toString();
            MenuView parent = all.stream().filter(m -> m.id().equals(wanted)).findFirst()
                    .orElseThrow(() -> invalid("父菜单不存在"));
            if (direct && ("ACTION".equals(parent.type())
                    || "PAGE".equals(parent.type()) && !"ACTION".equals(request.type()))) {
                throw invalid("父菜单类型不支持此子菜单");
            }
            direct = false;
            parentId = parent.parentId() == null ? null : Long.valueOf(parent.parentId());
        }
    }

    private List<MenuView> rows() {
        return jdbc.query("SELECT * FROM yc_menu ORDER BY sort_order, id", (rs, row) -> new MenuView(
                rs.getString("id"), rs.getString("parent_id"), rs.getString("menu_code"),
                rs.getString("menu_name"), rs.getString("menu_type"), rs.getString("component_key"),
                rs.getString("icon"), rs.getInt("sort_order"), rs.getBoolean("visible"),
                rs.getBoolean("enabled"), rs.getString("permission_code"), rs.getInt("revision"), List.of()));
    }

    private List<MenuView> tree(List<MenuView> all, String parent, LoginUser user) {
        List<MenuView> result = new ArrayList<>();
        for (MenuView menu : all) {
            if (!Objects.equals(parent, menu.parentId())) continue;
            if (user != null && (!menu.enabled() || !menu.visible() || "ACTION".equals(menu.type())
                    || menu.permission() != null && !PermissionGuard.allows(user, menu.permission()))) continue;
            List<MenuView> children = tree(all, menu.id(), user);
            if (user != null && "DIRECTORY".equals(menu.type()) && children.isEmpty()) continue;
            result.add(new MenuView(menu.id(), menu.parentId(), menu.code(), menu.name(), menu.type(),
                    menu.componentKey(), menu.icon(), menu.order(), menu.visible(), menu.enabled(),
                    menu.permission(), menu.revision(), children));
        }
        return List.copyOf(result);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
