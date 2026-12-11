/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.common.security;

import com.yicore.common.exception.BizException;
import java.util.Objects;

/** Tenant membership is loaded by the server on every authenticated request. */
public final class TenantGuard {
    private TenantGuard() { }

    public static void requirePlatform() {
        if (!PermissionGuard.requireUser().isSuperAdmin()) throw new BizException(403, "仅平台管理员可以执行此操作");
    }

    public static long current() {
        Long id = PermissionGuard.requireUser().getTenantId();
        if (id == null) throw new BizException(403, "当前用户缺少有效租户");
        return id;
    }

    public static boolean allows(LoginUser user, Long tenantId) {
        return user != null && tenantId != null && (user.isSuperAdmin()
                || user.getTenantId() != null && Objects.equals(user.getTenantId(), tenantId));
    }

    public static void require(Long tenantId) {
        if (!allows(PermissionGuard.requireUser(), tenantId)) throw new BizException(403, "数据不存在或不属于当前租户");
    }

    public static long assignment(Long requested) {
        var actor = PermissionGuard.requireUser();
        if (!actor.isSuperAdmin() && requested != null && !Objects.equals(requested, actor.getTenantId())) {
            throw new BizException(403, "不能修改数据的所属租户");
        }
        return actor.isSuperAdmin() && requested != null ? requested : current();
    }
}
