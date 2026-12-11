/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.system;

import com.yicore.common.security.RequirePermission;
import com.yicore.common.web.PageResult;
import com.yicore.common.web.R;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.List;

import static com.yicore.server.system.SystemModels.*;

@RestController
@RequestMapping("/api/system")
public class SystemController {
    private final UserManagementService users;
    private final RoleManagementService roles;
    private final MenuManagementService menus;

    public SystemController(UserManagementService users, RoleManagementService roles, MenuManagementService menus) {
        this.users = users;
        this.roles = roles;
        this.menus = menus;
    }

    @GetMapping("/users")
    @RequirePermission("system:user:read")
    public R<PageResult<UserView>> users(@RequestParam(name = "keyword", defaultValue = "") String keyword,
                                        @RequestParam(name = "current", defaultValue = "1") int current,
                                        @RequestParam(name = "size", defaultValue = "20") int size,
            @RequestParam(name = "tenantId", required = false) Long tenantId) {
        return R.ok(users.list(keyword, current, size, tenantId));
    }

    @PostMapping("/users")
    @RequirePermission("system:user:manage")
    public R<String> createUser(@Valid @RequestBody UserRequest request) {
        return R.ok(users.create(request));
    }

    @PutMapping("/users/{id}")
    @RequirePermission("system:user:manage")
    public R<Void> updateUser(@PathVariable("id") long id, @Valid @RequestBody UserRequest request) {
        users.update(id, request);
        return R.ok();
    }

    @DeleteMapping("/users/{id}")
    @RequirePermission("system:user:manage")
    public R<Void> deleteUser(@PathVariable("id") long id, @Valid @RequestBody RevisionRequest request) {
        users.delete(id, request.revision());
        return R.ok();
    }

    @PostMapping("/users/{id}/reset-password")
    @RequirePermission("system:user:manage")
    public R<Void> resetPassword(@PathVariable("id") long id, @Valid @RequestBody ResetPasswordRequest request) {
        users.resetPassword(id, request);
        return R.ok();
    }

    @PostMapping("/users/{id}/revoke-sessions")
    @RequirePermission("system:user:manage")
    public R<Void> revokeSessions(@PathVariable("id") long id, @Valid @RequestBody RevisionRequest request) {
        users.revoke(id, request.revision());
        return R.ok();
    }

    @GetMapping("/roles")
    @RequirePermission
    public R<PageResult<RoleView>> roles(@RequestParam(name = "tenantId", required = false) Long tenantId,
            @RequestParam(name = "keyword", defaultValue = "") String keyword,
            @RequestParam(name = "current", defaultValue = "1") int current,
            @RequestParam(name = "size", defaultValue = "20") int size,
            @RequestParam(name = "ids", required = false) String ids) {
        return R.ok(roles.list(tenantId, keyword, current, size, ids));
    }

    @GetMapping("/permissions")
    @RequirePermission
    public R<List<PermissionView>> permissions() {
        return R.ok(roles.permissions());
    }

    @PostMapping("/roles")
    @RequirePermission("system:role:manage")
    public R<String> createRole(@Valid @RequestBody RoleRequest request) {
        return R.ok(roles.save(null, request));
    }

    @PutMapping("/roles/{id}")
    @RequirePermission("system:role:manage")
    public R<Void> updateRole(@PathVariable("id") long id, @Valid @RequestBody RoleRequest request) {
        roles.save(id, request);
        return R.ok();
    }

    @DeleteMapping("/roles/{id}")
    @RequirePermission("system:role:manage")
    public R<Void> deleteRole(@PathVariable("id") long id, @Valid @RequestBody RevisionRequest request) {
        roles.delete(id, request.revision());
        return R.ok();
    }

    @GetMapping("/menus")
    @RequirePermission("system:menu:read")
    public R<List<MenuView>> menus() {
        return R.ok(menus.list());
    }

    @GetMapping("/permission-menus")
    @RequirePermission("system:role:read")
    public R<List<MenuView>> permissionMenus() {
        return R.ok(menus.permissionMenus());
    }

    @PostMapping("/menus")
    @RequirePermission("system:menu:manage")
    public R<String> createMenu(@Valid @RequestBody MenuRequest request) {
        return R.ok(menus.save(null, request));
    }

    @PutMapping("/menus/{id}")
    @RequirePermission("system:menu:manage")
    public R<Void> updateMenu(@PathVariable("id") long id, @Valid @RequestBody MenuRequest request) {
        menus.save(id, request);
        return R.ok();
    }

    @DeleteMapping("/menus/{id}")
    @RequirePermission("system:menu:manage")
    public R<Void> deleteMenu(@PathVariable("id") long id, @Valid @RequestBody RevisionRequest request) {
        menus.delete(id, request.revision());
        return R.ok();
    }
}
