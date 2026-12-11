/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.system;

import com.yicore.common.security.PermissionGuard;
import com.yicore.common.security.RequirePermission;
import com.yicore.common.web.R;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.stream.Collectors;

import static com.yicore.server.system.SystemModels.*;

@RestController
@RequestMapping("/api/auth")
@RequirePermission
public class SessionController {
    private final MenuManagementService menus;
    private final UserManagementService users;

    public SessionController(MenuManagementService menus, UserManagementService users) {
        this.menus = menus;
        this.users = users;
    }

    @GetMapping("/me")
    public R<SessionView> me() {
        var user = PermissionGuard.requireUser();
        return R.ok(new SessionView(user.getUserId().toString(), user.getUserName(), user.getNickName(),
                user.isSuperAdmin(), user.isMustChangePassword(), user.getAuthzRevision(),
                user.getPermissions(), user.getRoles().stream().map(String::valueOf).collect(Collectors.toSet()),
                menus.authorized(user), String.valueOf(user.getTenantId()), user.getTenantName(), user.isTenantAdmin()));
    }

    @PostMapping("/password")
    public R<Void> changePassword(@Valid @RequestBody ChangePasswordRequest request) {
        users.changePassword(request);
        return R.ok();
    }
}
