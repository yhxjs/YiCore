/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.common.security;

import com.yicore.common.exception.BizException;

/** 同时供 Web 边界和应用服务使用，权限始终来自服务端身份上下文。 */
public final class PermissionGuard {
    private PermissionGuard() {
    }

    public static LoginUser requireUser() {
        LoginUser user = SecurityContext.get();
        if (user == null || user.getUserId() == null) {
            throw new BizException(BizException.UNAUTHORIZED, "未登录");
        }
        return user;
    }

    public static void require(String permission) {
        LoginUser user = requireUser();
        if (permission != null && !permission.isBlank() && !allows(user, permission)) {
            throw new BizException(BizException.FORBIDDEN, "没有执行此操作的权限");
        }
    }

    public static boolean allows(LoginUser user, String permission) {
        return user != null && (user.isSuperAdmin()
                || user.getPermissions() != null && user.getPermissions().contains(permission));
    }

    public static void requireAny(String... permissions) {
        LoginUser user = requireUser();
        for (String permission : permissions) if (allows(user, permission)) return;
        throw new BizException(BizException.FORBIDDEN, "没有执行此操作的权限");
    }
}
