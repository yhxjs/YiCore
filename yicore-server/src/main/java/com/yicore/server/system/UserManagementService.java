/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.system;

import com.yicore.common.exception.BizException;
import com.yicore.common.security.PermissionGuard;
import com.yicore.common.security.TenantGuard;
import com.yicore.common.web.PageResult;
import com.yicore.server.auth.LoginAttemptLimiter;
import com.yicore.server.auth.PasswordPolicy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;

import static com.yicore.server.system.AdministrationSupport.*;
import static com.yicore.server.system.SystemModels.*;

@Service
public class UserManagementService {
    private final JdbcTemplate jdbc;
    private final AdministrationSupport administration;
    private final PasswordEncoder passwords;
    private final LoginAttemptLimiter passwordChecks;
    private final TransactionTemplate transactions;

    @Autowired
    public UserManagementService(JdbcTemplate jdbc, AdministrationSupport administration,
                                 LoginAttemptLimiter passwordChecks, PlatformTransactionManager transactions) {
        this(jdbc, administration, passwordChecks, transactions, new BCryptPasswordEncoder(12));
    }

    UserManagementService(JdbcTemplate jdbc, AdministrationSupport administration,
                          LoginAttemptLimiter passwordChecks, PlatformTransactionManager transactions,
                          PasswordEncoder passwords) {
        this.jdbc = jdbc;
        this.administration = administration;
        this.passwordChecks = passwordChecks;
        this.transactions = new TransactionTemplate(transactions);
        this.passwords = passwords;
    }

    public PageResult<UserView> list(String keyword, int current, int size, Long tenantId) {
        PermissionGuard.require("system:user:read");
        int page = Math.max(1, current);
        int limit = Math.min(100, Math.max(1, size));
        String query = keyword == null ? "" : keyword.trim();
        String filter = " FROM yc_user WHERE del_flag = 0 AND (LOCATE(?, username) > 0 "
                + "OR LOCATE(?, display_name) > 0)";
        var args = new java.util.ArrayList<Object>(List.of(query, query));
        if (!PermissionGuard.requireUser().isSuperAdmin() || tenantId != null) { filter += " AND tenant_id = ?"; args.add(TenantGuard.assignment(tenantId)); }
        Long total = jdbc.queryForObject("SELECT COUNT(*)" + filter, Long.class, args.toArray());
        args.add(limit); args.add((long) (page - 1) * limit);
        List<UserView> users = jdbc.query(
                "SELECT id, username, display_name, enabled, must_change_password, authz_revision, revision, tenant_id, (SELECT tenant_name FROM yc_tenant t WHERE t.id = yc_user.tenant_id) AS tenant_name"
                        + filter + " ORDER BY id LIMIT ? OFFSET ?", (rs, row) -> new UserView(
                        rs.getString("id"), rs.getString("username"), rs.getString("display_name"),
                        rs.getBoolean("enabled"), rs.getBoolean("must_change_password"),
                        rs.getLong("authz_revision"), rs.getInt("revision"), List.of(), rs.getString("tenant_id"), rs.getString("tenant_name")),
                args.toArray());
        var roleIds = new java.util.HashMap<String, java.util.List<String>>();
        if (!users.isEmpty()) {
            String placeholders = String.join(",", java.util.Collections.nCopies(users.size(), "?"));
            jdbc.query("SELECT user_id, role_id FROM yc_user_role WHERE user_id IN (" + placeholders + ") ORDER BY role_id",
                    (org.springframework.jdbc.core.RowCallbackHandler) row -> roleIds
                            .computeIfAbsent(row.getString("user_id"), ignored -> new java.util.ArrayList<>())
                            .add(row.getString("role_id")), users.stream().map(u -> Long.valueOf(u.id())).toArray());
        }
        var views = users.stream().map(u -> new UserView(u.id(), u.username(), u.displayName(), u.enabled(),
                u.mustChangePassword(), u.authzRevision(), u.revision(),
                roleIds.getOrDefault(u.id(), List.of()), u.tenantId(), u.tenantName())).toList();
        return PageResult.of(views, total, page, limit);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public String create(UserRequest request) {
        PermissionGuard.require("system:user:manage");
        String username = request.username().trim();
        PasswordPolicy.validate(username, request.password());
        String encoded = encodeManagedPassword(request.password());
        return transactions.execute(status -> {
            administration.lock("system:user:manage");
            long tenant = TenantGuard.assignment(request.tenantId());
            administration.requireEnabledTenant(tenant);
            validateRoles(request, tenant);
            try {
                jdbc.update("""
                        INSERT INTO yc_user(username, password_hash, display_name, enabled, must_change_password, tenant_id)
                        VALUES (?, ?, ?, ?, 1, ?)
                        """, username, encoded, request.displayName().trim(), request.enabled() ? 1 : 0, tenant);
            } catch (DuplicateKeyException e) {
                throw invalid("用户名已存在");
            }
            Long id = jdbc.queryForObject("SELECT id FROM yc_user WHERE username = ?", Long.class, username);
            replaceRoles(id, request);
            administration.audit("user:create", "USER", id,
                    Map.of("username", username, "roles", request.roleIds()));
            administration.assertActiveAdministrator();
            administration.changed();
            return String.valueOf(id);
        });
    }

    @Transactional
    public void update(long id, UserRequest request) {
        administration.lock("system:user:manage");
        administration.assertUserManageable(id);
        long previousTenant = administration.tenantOf("yc_user", id);
        long tenant = request.tenantId() == null ? previousTenant : TenantGuard.assignment(request.tenantId());
        administration.requireEnabledTenant(tenant);
        if (tenant != previousTenant) {
            TenantGuard.requirePlatform();
            if (jdbc.queryForObject("SELECT COUNT(*) FROM yc_user_role ur JOIN yc_role r ON r.id = ur.role_id WHERE ur.user_id = ? AND r.role_code = 'SUPER_ADMIN'", Integer.class, id) > 0) throw invalid("平台管理员不能移入业务租户");
        }
        validateRoles(request, tenant);
        String existing = username(id);
        if (!existing.equals(request.username())) throw invalid("登录名创建后不可修改");
        if (request.password() != null && !request.password().isBlank()) {
            throw invalid("请使用重置密码操作修改密码");
        }
        expectRevision(jdbc.update("""
                UPDATE yc_user SET display_name = ?, enabled = ?, tenant_id = ?, revision = revision + 1,
                    authz_revision = authz_revision + 1, token_version = token_version + 1,
                    update_time = CURRENT_TIMESTAMP
                WHERE id = ? AND revision = ? AND del_flag = 0
                """, request.displayName().trim(), request.enabled() ? 1 : 0, tenant, id, request.revision()));
        replaceRoles(id, request);
        administration.assertActiveAdministrator();
        administration.audit("user:update", "USER", id,
                Map.of("enabled", request.enabled(), "roles", request.roleIds()));
        administration.changed();
    }

    @Transactional
    public void delete(long id, int revision) {
        administration.lock("system:user:manage");
        administration.assertUserManageable(id);
        expectRevision(jdbc.update("""
                UPDATE yc_user SET del_flag = 1, enabled = 0, token_version = token_version + 1,
                    authz_revision = authz_revision + 1, revision = revision + 1,
                    update_time = CURRENT_TIMESTAMP WHERE id = ? AND revision = ? AND del_flag = 0
                """, id, revision));
        administration.assertActiveAdministrator();
        administration.audit("user:delete", "USER", id, Map.of());
        administration.changed();
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void resetPassword(long id, ResetPasswordRequest request) {
        PermissionGuard.require("system:user:manage");
        administration.assertUserManageable(id);
        PasswordPolicy.validate(username(id), request.password());
        String encoded = encodeManagedPassword(request.password());
        transactions.executeWithoutResult(status -> {
            administration.lock("system:user:manage");
            administration.assertUserManageable(id);
            expectRevision(jdbc.update("""
                    UPDATE yc_user SET password_hash = ?, must_change_password = 1,
                        token_version = token_version + 1, revision = revision + 1, update_time = CURRENT_TIMESTAMP
                    WHERE id = ? AND revision = ? AND del_flag = 0
                    """, encoded, id, request.revision()));
            administration.audit("user:reset-password", "USER", id, Map.of());
            administration.changed();
        });
    }

    @Transactional
    public void revoke(long id, int revision) {
        administration.lock("system:user:manage");
        administration.assertUserManageable(id);
        expectRevision(jdbc.update("""
                UPDATE yc_user SET token_version = token_version + 1, revision = revision + 1,
                    update_time = CURRENT_TIMESTAMP WHERE id = ? AND revision = ? AND del_flag = 0
                """, id, revision));
        administration.audit("user:revoke-sessions", "USER", id, Map.of());
        administration.changed();
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void changePassword(ChangePasswordRequest request) {
        var user = PermissionGuard.requireUser();
        long id = user.getUserId();
        PasswordPolicy.validate(user.getUserName(), request.newPassword());
        passwordChecks.acquirePasswordChange(id);
        PasswordState before;
        String encoded;
        try {
            before = passwordState(id, false);
            if (before.tokenVersion() != user.getTokenVersion()) throw new BizException(BizException.UNAUTHORIZED, "令牌无效或已撤销");
            if (!passwords.matches(request.currentPassword(), before.hash())) throw invalid("当前密码不正确");
            if (passwords.matches(request.newPassword(), before.hash())) throw invalid("新密码不能与当前密码相同");
            encoded = passwords.encode(request.newPassword());
        } finally {
            passwordChecks.release();
        }
        // 密码计算不持事务；写入前加锁复核身份，防止覆盖并发改密或吊销。
        transactions.executeWithoutResult(status -> {
            administration.lock("");
            if (!before.equals(passwordState(id, true))) {
                throw new BizException(BizException.CONFLICT, "账号信息已变化，请刷新后重试");
            }
            expectRevision(jdbc.update("""
                    UPDATE yc_user SET password_hash = ?, must_change_password = 0,
                        token_version = token_version + 1, revision = revision + 1, update_time = CURRENT_TIMESTAMP
                    WHERE id = ?
                    """, encoded, id));
            administration.audit("user:change-password", "USER", id, Map.of());
            administration.changed();
        });
    }

    private PasswordState passwordState(long id, boolean lock) {
        var states = jdbc.query("SELECT password_hash, token_version, revision FROM yc_user "
                        + "WHERE id = ? AND enabled = 1 AND del_flag = 0" + (lock ? " FOR UPDATE" : ""),
                (row, index) -> new PasswordState(row.getString(1), row.getLong(2), row.getInt(3)), id);
        if (states.isEmpty()) throw new BizException(BizException.UNAUTHORIZED, "令牌无效或已撤销");
        return states.getFirst();
    }

    private record PasswordState(String hash, long tokenVersion, int revision) { }

    private String encodeManagedPassword(String password) {
        passwordChecks.acquirePasswordWrite(PermissionGuard.requireUser().getUserId());
        try {
            return passwords.encode(password);
        } finally {
            passwordChecks.release();
        }
    }

    private void validateRoles(UserRequest request, long tenant) {
        if (request.roleIds() == null) throw invalid("角色列表不能为空");
        for (Long role : request.roleIds()) {
            administration.assertRoleGrantable(role);
            if (administration.tenantOf("yc_role", role) != tenant) throw forbidden("不能分配其他租户的角色");
        }
    }

    private void replaceRoles(long id, UserRequest request) {
        jdbc.update("DELETE FROM yc_user_role WHERE user_id = ?", id);
        for (Long role : request.roleIds()) {
            jdbc.update("INSERT INTO yc_user_role(user_id, role_id) VALUES (?, ?)", id, role);
        }
    }

    private String username(long id) {
        var values = jdbc.queryForList("SELECT username FROM yc_user WHERE id = ? AND del_flag = 0",
                String.class, id);
        if (values.isEmpty()) throw new BizException(BizException.NOT_FOUND, "用户不存在");
        return values.getFirst();
    }
}
