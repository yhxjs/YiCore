/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.auth;

import com.yicore.common.exception.BizException;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;

/** 初始化、管理重置和自助改密采用相同的 BCrypt 输入边界。 */
public final class PasswordPolicy {
    private static final Set<String> COMMON = Set.of(
            "password1234", "admin12345678", "123456789012", "qwerty123456");

    private PasswordPolicy() {
    }

    public static void validate(String username, String password) {
        if (password == null || password.length() < 12
                || password.getBytes(StandardCharsets.UTF_8).length > 72
                || password.equalsIgnoreCase(username)
                || COMMON.contains(password.toLowerCase(Locale.ROOT))) {
            throw new BizException(BizException.BAD_REQUEST,
                    "密码至少 12 个字符且不超过 72 个 UTF-8 字节，不能使用常见密码或与用户名相同");
        }
    }
}
