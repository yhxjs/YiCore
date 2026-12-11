/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.auth;

import com.yicore.common.exception.BizException;
import com.yicore.server.security.AdminTokenValidator;
import com.yicore.server.auth.domain.AdminUser;
import com.yicore.server.security.JwtService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 首次管理员初始化和用户登录；身份统一存储于 yc_user。
 */
@Service
public class AuthService {

    private static final String CFG_INITIALIZED = "initialized";

    private static final int BCRYPT_STRENGTH = 12;

    /** 不存在的用户也执行同成本密码校验，降低用户名时序枚举风险。 */
    private static final String DUMMY_PASSWORD_HASH = new BCryptPasswordEncoder(BCRYPT_STRENGTH)
            .encode("yicore-timing-equalizer-dummy-password");

    private final JdbcTemplate jdbcTemplate;
    private final JwtService jwtService;
    private final PasswordEncoder passwordEncoder;
    private AdminTokenValidator adminTokenValidator;

    @Autowired
    public AuthService(JdbcTemplate jdbcTemplate, JwtService jwtService) {
        this(jdbcTemplate, jwtService, new BCryptPasswordEncoder(BCRYPT_STRENGTH));
    }

    public AuthService(JdbcTemplate jdbcTemplate, JwtService jwtService, PasswordEncoder passwordEncoder) {
        this.jdbcTemplate = jdbcTemplate;
        this.jwtService = jwtService;
        this.passwordEncoder = passwordEncoder;
    }

    public boolean isInitialized() {
        List<String> values = jdbcTemplate.query(
                "SELECT config_value FROM yc_sys_config WHERE config_key = ?",
                (rs, rowNum) -> rs.getString(1),
                CFG_INITIALIZED);
        if (values.isEmpty() || values.get(0) == null) {
            return false;
        }
        return "true".equalsIgnoreCase(values.get(0).trim());
    }

    public Map<String, Object> status() {
        Map<String, Object> map = new HashMap<>();
        map.put("initialized", isInitialized());
        return map;
    }

    /** 吊销点回调（可选）：身份变更提交后，使并发中的旧身份校验失效。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAdminTokenValidator(AdminTokenValidator adminTokenValidator) {
        this.adminTokenValidator = adminTokenValidator;
    }

    /** 推进 token_version 使该管理员的全部既有 JWT 立即失效（单管理员，注销/登出用）。 */
    @Transactional
    public void revokeSessions(String username) {
        if (!org.springframework.util.StringUtils.hasText(username)) {
            throw new BizException(BizException.BAD_REQUEST, "注销需要已认证用户");
        }
        int updated = jdbcTemplate.update(
                "UPDATE yc_user SET token_version = token_version + 1, update_time = NOW() "
                        + "WHERE username = ? AND del_flag = 0",
                username.trim());
        if (updated != 1) {
            throw new BizException(BizException.NOT_FOUND, "待注销的账号不存在");
        }
        invalidateTokensAfterCommit();
    }

    @Transactional
    public void init(String username, String password) {
        if (!StringUtils.hasText(username) || !StringUtils.hasText(password)) {
            throw new BizException(BizException.BAD_REQUEST, "用户名和密码不能为空");
        }
        String normalizedUsername = username.trim();
        PasswordPolicy.validate(normalizedUsername, password);
        String initialized = jdbcTemplate.queryForObject(
                "SELECT config_value FROM yc_sys_config WHERE config_key = ? FOR UPDATE",
                String.class,
                CFG_INITIALIZED);
        if (initialized == null) {
            throw new BizException(BizException.INTERNAL_ERROR, "系统初始化配置缺失");
        }
        if ("true".equalsIgnoreCase(initialized.trim())) {
            throw new BizException(BizException.CONFLICT, "系统已初始化");
        }
        String hash = passwordEncoder.encode(password);
        jdbcTemplate.update(
                "INSERT INTO yc_user (username, password_hash, del_flag) VALUES (?, ?, 0)",
                normalizedUsername, hash);
        jdbcTemplate.update(
                "INSERT INTO yc_user_role (user_id, role_id) SELECT id, 1 FROM yc_user WHERE username = ?",
                normalizedUsername);
        int updated = jdbcTemplate.update(
                "UPDATE yc_sys_config SET config_value = 'true' WHERE config_key = ?",
                CFG_INITIALIZED);
        if (updated != 1) {
            throw new BizException(BizException.INTERNAL_ERROR, "系统初始化配置更新失败");
        }
    }

    public Map<String, Object> login(String username, String password) {
        return login(username, password, ignored -> { });
    }

    /** 在同一次账号查询后、BCrypt 前按实际命中的账号执行登录保护，遵循数据库身份等价规则。 */
    Map<String, Object> login(String username, String password, Consumer<String> beforePasswordCheck) {
        if (!StringUtils.hasText(username) || !StringUtils.hasText(password)) {
            throw new BizException(BizException.UNAUTHORIZED, "用户名或密码错误");
        }
        List<AdminUser> users = jdbcTemplate.query(
                "SELECT id, username, password_hash, token_version, display_name, must_change_password "
                        + "FROM yc_user WHERE username = ? AND del_flag = 0 AND enabled = 1 AND EXISTS (SELECT 1 FROM yc_tenant t WHERE t.id = yc_user.tenant_id AND t.enabled = 1)",
                (rs, rowNum) -> {
                    AdminUser u = new AdminUser();
                    u.setId(rs.getLong("id"));
                    u.setUsername(rs.getString("username"));
                    u.setPasswordHash(rs.getString("password_hash"));
                    u.setTokenVersion(rs.getLong("token_version"));
                    u.setDisplayName(rs.getString("display_name"));
                    u.setMustChangePassword(rs.getBoolean("must_change_password"));
                    return u;
                },
                username.trim());
        beforePasswordCheck.accept(users.isEmpty() ? username.trim() : users.get(0).getUsername());
        if (users.isEmpty()) {
            // 用户不存在也执行一次等成本 matches，再抛与密码错误相同的统一错误，
            // 避免在 BCrypt 之前 short-circuit 造成时序型用户名枚举。
            passwordEncoder.matches(password, DUMMY_PASSWORD_HASH);
            throw new BizException(BizException.UNAUTHORIZED, "用户名或密码错误");
        }
        AdminUser user = users.get(0);
        if (!passwordEncoder.matches(password, user.getPasswordHash())) {
            throw new BizException(BizException.UNAUTHORIZED, "用户名或密码错误");
        }
        String token = jwtService.createToken(
                user.getId(), user.getUsername(),
                StringUtils.hasText(user.getDisplayName()) ? user.getDisplayName() : user.getUsername(),
                user.getTokenVersion());
        Map<String, Object> result = new HashMap<>();
        result.put("token", token);
        result.put("username", user.getUsername());
        result.put("userId", user.getId().toString());
        result.put("mustChangePassword", user.isMustChangePassword());
        return result;
    }

    public boolean hasActiveAdmin(String username) {
        if (!StringUtils.hasText(username)) {
            return false;
        }
        Integer matches = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM yc_user WHERE username = ? AND del_flag = 0 AND enabled = 1",
                Integer.class,
                username.trim());
        return matches != null && matches > 0;
    }

    /** 解锁与登录使用数据库实际匹配的存储用户名，避免排序规则等价别名分裂保护预算。 */
    String resolveActiveUsername(String username) {
        if (!StringUtils.hasText(username)) {
            return null;
        }
        List<String> users = jdbcTemplate.queryForList(
                "SELECT username FROM yc_user WHERE username = ? AND del_flag = 0 AND enabled = 1",
                String.class, username.trim());
        return users.isEmpty() ? null : users.get(0);
    }

    /** 重置用：清空管理员并标记未初始化 */
    @Transactional
    public void wipeAdminAndUninitialize() {
        jdbcTemplate.update("DELETE FROM yc_user");
        invalidateTokensAfterCommit();
        int updated = jdbcTemplate.update(
                "UPDATE yc_sys_config SET config_value = 'false' WHERE config_key = ?",
                CFG_INITIALIZED);
        if (updated == 0) {
            jdbcTemplate.update(
                    "INSERT INTO yc_sys_config (config_key, config_value) VALUES (?, 'false')",
                    CFG_INITIALIZED);
        }
    }

    /** 提交后清缓存，避免并发查询重新缓存尚未提交的旧版本；回滚不吊销。 */
    private void invalidateTokensAfterCommit() {
        if (adminTokenValidator == null) {
            return;
        }
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    adminTokenValidator.invalidateAll();
                }
            });
        } else {
            adminTokenValidator.invalidateAll();
        }
    }
}
