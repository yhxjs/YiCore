/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.common.security;

public final class SecurityContext {

    private static final ThreadLocal<LoginUser> HOLDER = new ThreadLocal<>();

    private SecurityContext() {
    }

    public static void set(LoginUser user) {
        HOLDER.set(user);
    }

    public static LoginUser get() {
        return HOLDER.get();
    }

    public static void clear() {
        HOLDER.remove();
    }

    public static Long currentUserId() {
        LoginUser user = get();
        return user != null ? user.getUserId() : null;
    }

    public static String currentUsername() {
        LoginUser user = get();
        return user != null ? user.getUserName() : null;
    }

    public static String currentNickName() {
        LoginUser user = get();
        return user != null ? user.getNickName() : null;
    }

    /**
     * 当前用户名；未登录或用户名为空时返回 {@code "system"}（供引擎审计字段使用）。
     */
    public static String currentUsernameOrSystem() {
        String name = currentUsername();
        if (name == null || name.isBlank()) {
            return "system";
        }
        return name;
    }
}
