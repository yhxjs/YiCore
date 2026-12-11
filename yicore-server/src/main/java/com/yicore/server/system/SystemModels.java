/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.system;

import jakarta.validation.constraints.*;

import java.util.List;
import java.util.Set;

/** 管理接口只返回公开身份和授权信息，不返回密码哈希或会话凭证。 */
public final class SystemModels {
    private SystemModels() {
    }

    public record UserView(String id, String username, String displayName, boolean enabled,
                           boolean mustChangePassword, long authzRevision, int revision,
                           List<String> roleIds, String tenantId, String tenantName) {
    }

    public record UserRequest(
            @NotBlank @Size(max = 64) String username,
            @NotBlank @Size(max = 128) String displayName,
            boolean enabled,
            @Size(max = 72) String password,
            @NotNull @Size(max = 100) Set<@NotNull @Positive Long> roleIds,
            @Positive Integer revision, @Positive Long tenantId) {
    }

    public record RoleView(String id, String code, String name, String description, boolean enabled,
                           int revision, List<String> permissions, String tenantId) {
    }

    public record RoleRequest(
            @NotBlank @Pattern(regexp = "[A-Z][A-Z0-9_]{1,63}") String code,
            @NotBlank @Size(max = 128) String name,
            @NotNull @Size(max = 512) String description,
            boolean enabled,
            @NotNull @Size(max = 500) Set<@NotBlank @Size(max = 128) String> permissions,
            @Positive Integer revision, @Positive Long tenantId) {
    }

    public record PermissionView(String code, String name, String category) {
    }

    public record RevisionRequest(@Positive int revision) {
    }

    public record ResetPasswordRequest(@NotBlank @Size(max = 72) String password,
                                       @Positive int revision) {
    }

    public record ChangePasswordRequest(@NotBlank @Size(max = 72) String currentPassword,
                                        @NotBlank @Size(max = 72) String newPassword) {
    }

    public record MenuView(String id, String parentId, String code, String name, String type,
                           String componentKey, String icon, int order, boolean visible,
                           boolean enabled, String permission, int revision, List<MenuView> children) {
    }

    public record MenuRequest(
            @Positive Long parentId,
            @NotBlank @Pattern(regexp = "[a-zA-Z][a-zA-Z0-9:_-]{0,127}") String code,
            @NotBlank @Size(max = 128) String name,
            @NotBlank @Pattern(regexp = "DIRECTORY|PAGE|ACTION") String type,
            @Size(max = 64) String componentKey,
            @NotNull @Size(max = 64) String icon,
            int order, boolean visible, boolean enabled,
            @Size(max = 128) String permission,
            @Positive Integer revision) {
    }

    public record SessionView(String userId, String username, String displayName, boolean superAdmin,
                              boolean mustChangePassword, long authzRevision, Set<String> permissions,
                              Set<String> roleIds, List<MenuView> menus, String tenantId, String tenantName, boolean tenantAdmin) {
    }

    public record ResourceView(String id, String name, String type) { }

    public record ResourceGrantView(String type, String resourceId, List<String> permissions) { }

    public record ResourceGrantRequest(@Positive int revision,
                                       @NotNull @Size(max = 100) Set<@NotBlank String> permissions) { }

    public record AuditView(String id, String actorId, String actorName, String action,
                            String resourceType, String resourceId, String details, String createdAt) { }
}
