/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.common.security;

import lombok.Data;

import java.util.HashSet;
import java.util.Set;

@Data
public class LoginUser {

    private Long userId;

    private String userName;

    private String nickName;

    private Long tokenVersion;

    /** 每次请求从数据库加载，不能信任 JWT 或浏览器提交的授权信息。 */
    private Long authzRevision;

    private boolean superAdmin;

    private Long tenantId;

    private String tenantName;

    private boolean tenantAdmin;

    private boolean mustChangePassword;

    /** 有效角色授予的操作和受保护节点权限码。 */
    private Set<String> permissions = new HashSet<>();

    private Set<Long> roles = new HashSet<>();
}
