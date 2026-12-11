/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.auth;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.nio.charset.StandardCharsets;

@Data
public class AuthRequest {

    @NotBlank(message = "username 不能为空")
    @Size(max = 64, message = "username 长度不能超过64")
    private String username;

    @NotBlank(message = "password 不能为空")
    @Size(max = 72, message = "password UTF-8 长度不能超过72字节")
    private String password;

    @Size(max = 128, message = "deviceId 长度不能超过128")
    private String deviceId;

    @Size(max = 128, message = "sessionId 长度不能超过128")
    private String sessionId;

    @JsonIgnore
    @AssertTrue(message = "password UTF-8 长度不能超过72字节")
    public boolean isPasswordWithinBcryptLimit() {
        return password == null || password.getBytes(StandardCharsets.UTF_8).length <= 72;
    }
}
