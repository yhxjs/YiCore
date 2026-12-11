/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.auth.domain;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 登录查询所需的 yc_user 身份字段。
 */
@Data
public class AdminUser {

    private Long id;
    private String username;
    private String passwordHash;
    private Long tokenVersion;
    private String displayName;
    private boolean mustChangePassword;
    private Integer delFlag;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
