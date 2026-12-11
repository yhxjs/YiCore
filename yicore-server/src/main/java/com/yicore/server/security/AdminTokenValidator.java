/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.security;

import com.yicore.common.exception.BizException;
import com.yicore.common.security.LoginUser;
import com.yicore.common.web.TraceIdUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/** 每次请求读取同一数据库快照中的身份、有效角色与权限，撤权不等待 JWT 过期。 */
@Service
public class AdminTokenValidator implements com.yicore.common.security.CurrentIdentityValidator {
    private static final Logger log = LoggerFactory.getLogger(AdminTokenValidator.class);
    private final JdbcTemplate jdbcTemplate;
    private final AtomicLong revocationGeneration = new AtomicLong();

    public AdminTokenValidator(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void validate(LoginUser user) {
        if (user == null || user.getUserId() == null || !StringUtils.hasText(user.getUserName())
                || user.getTokenVersion() == null || user.getTokenVersion() <= 0) {
            throw unauthorized();
        }
        long generation = revocationGeneration.get();
        try {
            List<AccessRow> rows = jdbcTemplate.query("""
                    SELECT u.display_name, u.authz_revision, u.must_change_password, u.tenant_id, t.tenant_name,
                           r.id AS role_id, r.role_code, rp.permission_code
                    FROM yc_user u
                    JOIN yc_tenant t ON t.id = u.tenant_id AND t.enabled = 1
                    LEFT JOIN yc_user_role ur ON ur.user_id = u.id
                    LEFT JOIN yc_role r ON r.id = ur.role_id AND r.enabled = 1 AND r.tenant_id = u.tenant_id
                    LEFT JOIN yc_role_permission rp ON rp.role_id = r.id
                    WHERE u.id = ? AND u.username = ? AND u.token_version = ?
                          AND u.enabled = 1 AND u.del_flag = 0
                    """, (rs, row) -> new AccessRow(
                    rs.getString("display_name"), rs.getLong("authz_revision"),
                    rs.getBoolean("must_change_password"), rs.getObject("role_id", Long.class),
                    rs.getString("role_code"), rs.getString("permission_code"), rs.getLong("tenant_id"), rs.getString("tenant_name")),
                    user.getUserId(), user.getUserName(), user.getTokenVersion());
            if (rows.isEmpty() || generation != revocationGeneration.get()) {
                throw unauthorized();
            }
            Set<Long> roles = new HashSet<>();
            Set<String> permissions = new HashSet<>();
            boolean superAdmin = false;
            for (AccessRow row : rows) {
                if (row.roleId() != null) roles.add(row.roleId());
                if (row.permission() != null) permissions.add(row.permission());
                superAdmin |= "SUPER_ADMIN".equals(row.roleCode()) && row.tenantId() == 1;
            }
            AccessRow identity = rows.getFirst();
            user.setNickName(StringUtils.hasText(identity.displayName())
                    ? identity.displayName() : user.getUserName());
            user.setAuthzRevision(identity.revision());
            user.setMustChangePassword(identity.mustChangePassword());
            user.setSuperAdmin(superAdmin);
            user.setTenantId(identity.tenantId());
            user.setTenantName(identity.tenantName());
            user.setTenantAdmin(rows.stream().anyMatch(row -> "TENANT_ADMIN".equals(row.roleCode())));
            user.setRoles(Set.copyOf(roles));
            user.setPermissions(Set.copyOf(permissions));
        } catch (DataAccessException failure) {
            log.error("identity authorization storage unavailable, traceId={}, failureType={}",
                    TraceIdUtil.getOrCreate(), failure.getClass().getName());
            throw new BizException(BizException.SERVICE_UNAVAILABLE, "认证服务暂时不可用");
        }
    }

    /** 提交后的撤销点拒绝本进程已经读到旧快照、但尚未交付的身份校验。 */
    public void invalidateAll() {
        revocationGeneration.incrementAndGet();
    }

    private static BizException unauthorized() {
        return new BizException(BizException.UNAUTHORIZED, "令牌无效或已撤销");
    }

    private record AccessRow(String displayName, long revision, boolean mustChangePassword,
                             Long roleId, String roleCode, String permission, long tenantId, String tenantName) {
    }
}
