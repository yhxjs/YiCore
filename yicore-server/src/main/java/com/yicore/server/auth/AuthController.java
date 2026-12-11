/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.auth;

import com.yicore.common.web.R;
import com.yicore.common.security.SecurityContext;
import com.yicore.common.exception.BizException;
import com.yicore.server.security.AdminTokenValidator;
import com.yicore.server.security.SessionCredentials;
import com.yicore.server.security.SecuritySecretValidator;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.http.ResponseCookie;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    static final String BOOTSTRAP_TOKEN_HEADER = "X-Bootstrap-Token";
    /** init 限流的固定账号作用域：所有来源共享同一账号计数窗口。 */
    private static final String BOOTSTRAP_ATTEMPT_ACCOUNT = "<bootstrap>";
    static final String TOKEN_COOKIE = SessionCredentials.TOKEN_COOKIE;

    private final AuthService authService;
    private final LoginAttemptLimiter loginAttemptLimiter;
    private final TrustedProxyClientAddressResolver clientAddressResolver;
    private final com.yicore.server.security.JwtService jwtService;
    private final AdminTokenValidator adminTokenValidator;
    private final byte[] bootstrapTokenHash;
    private final boolean cookieSecure;
    private final long cookieMaxAgeSeconds;

    public AuthController(
            AuthService authService,
            LoginAttemptLimiter loginAttemptLimiter,
            TrustedProxyClientAddressResolver clientAddressResolver,
            com.yicore.server.security.JwtService jwtService,
            AdminTokenValidator adminTokenValidator,
            @Value("${yicore.security.bootstrap-token}") String bootstrapToken,
            @Value("${yicore.security.cookie-secure:false}") boolean cookieSecure,
            @Value("${yicore.security.jwt-expire-ms:86400000}") long jwtExpireMs) {
        this.authService = authService;
        this.loginAttemptLimiter = loginAttemptLimiter;
        this.clientAddressResolver = clientAddressResolver;
        this.jwtService = jwtService;
        this.adminTokenValidator = adminTokenValidator;
        SecuritySecretValidator.requireStrong(
                "yicore.security.bootstrap-token", bootstrapToken);
        this.bootstrapTokenHash = hash(bootstrapToken);
        this.cookieSecure = cookieSecure;
        this.cookieMaxAgeSeconds = Math.max(1, jwtExpireMs / 1000);
    }

    @GetMapping("/status")
    public R<Map<String, Object>> status(HttpServletRequest request, HttpServletResponse response) {
        Map<String, Object> body;
        try {
            body = new java.util.HashMap<>(authService.status());
        } catch (DataAccessException unavailable) {
            throw authenticationUnavailable(unavailable);
        }
        body.put("authenticated", hasValidSessionToken(request, response));
        return R.ok(body);
    }

    private boolean hasValidSessionToken(HttpServletRequest request, HttpServletResponse response) {
        String token = SessionCredentials.resolveToken(request);
        if (token == null) {
            SessionCredentials.clearInvalidCookie(request, response);
            return false;
        }
        try {
            jwtService.validateToken(token, adminTokenValidator);
            return true;
        } catch (BizException failure) {
            if (failure.getCode() == BizException.UNAUTHORIZED) {
                SessionCredentials.clearInvalidCookie(request, response);
                return false;
            }
            throw failure;
        } catch (RuntimeException unavailable) {
            throw authenticationUnavailable(unavailable);
        }
    }

    private static BizException authenticationUnavailable(Throwable cause) {
        BizException failure = new BizException(BizException.SERVICE_UNAVAILABLE, "认证服务暂时不可用");
        failure.initCause(cause);
        return failure;
    }

    @PostMapping("/init")
    public R<Void> init(
            @RequestHeader(value = BOOTSTRAP_TOKEN_HEADER, required = false)
            String bootstrapToken,
            @RequestBody @Valid AuthRequest request,
            HttpServletRequest servletRequest) {
        // bootstrap token 是管理员初始化的唯一门禁，必须与 login 同样受固定窗口限流保护，
        // 防止未初始化实例被在线高频猜测。
        String remoteAddress = clientAddressResolver.resolve(servletRequest);
        LoginAttemptContext attempt = LoginAttemptContext.from(
                BOOTSTRAP_ATTEMPT_ACCOUNT, remoteAddress, null, null);
        loginAttemptLimiter.checkAllowed(attempt);
        if (!MessageDigest.isEqual(bootstrapTokenHash, hash(bootstrapToken))) {
            loginAttemptLimiter.onFailure(attempt);
            loginAttemptLimiter.checkAllowed(attempt);
            throw new BizException(BizException.UNAUTHORIZED, "初始化凭证无效");
        }
        authService.init(request.getUsername(), request.getPassword());
        return R.ok();
    }

    @PostMapping("/login")
    public R<Map<String, Object>> login(
            @RequestBody @Valid AuthRequest request,
            @RequestParam(name = "client", required = false) String client,
            HttpServletRequest servletRequest,
            HttpServletResponse servletResponse) {
        String username = request.getUsername();
        String remoteAddress = clientAddressResolver.resolve(servletRequest);
        AtomicReference<LoginAttemptContext> attempt = new AtomicReference<>(LoginAttemptContext.from(
                username,
                remoteAddress,
                request.getDeviceId(),
                request.getSessionId()));
        // 地址请求预算与 BCrypt 并发保护先执行；账号预算在数据库解析身份后、密码校验前执行。
        loginAttemptLimiter.acquire(attempt.get());
        try {
            Map<String, Object> result;
            try {
                result = authService.login(username, request.getPassword(), canonicalUsername -> {
                    attempt.set(LoginAttemptContext.from(canonicalUsername, remoteAddress,
                            request.getDeviceId(), request.getSessionId()));
                    loginAttemptLimiter.checkAllowed(attempt.get());
                });
            } catch (BizException failure) {
                if (failure.getCode() == 401) {
                    loginAttemptLimiter.onFailure(attempt.get());
                    loginAttemptLimiter.checkAllowed(attempt.get());
                }
                throw failure;
            }
            loginAttemptLimiter.onSuccess(attempt.get());
            issueTokenCookie((String) result.get("token"), servletRequest, servletResponse);
            // 契约：浏览器 SPA 默认不回传 JWT 明文（会话仅经 HttpOnly Cookie）；
            // 程序化客户端显式以 client=api 请求时才在响应体携带 token。
            return R.ok("api".equals(client) ? result : withoutToken(result));
        } finally {
            loginAttemptLimiter.release();
        }
    }

    private static Map<String, Object> withoutToken(Map<String, Object> result) {
        Map<String, Object> body = new java.util.HashMap<>(result);
        body.remove("token");
        return body;
    }

    /** 仅续签已通过认证的会话，保留 tokenVersion，退出和吊销仍立即生效。 */
    @PostMapping("/refresh")
    @com.yicore.common.security.RequirePermission
    public R<Void> refresh(HttpServletRequest request, HttpServletResponse response) {
        var user = com.yicore.common.security.PermissionGuard.requireUser();
        String token = jwtService.createToken(
                user.getUserId(), user.getUserName(), user.getNickName(), user.getTokenVersion());
        issueTokenCookie(token, request, response);
        response.setHeader("Cache-Control", "no-store");
        return R.ok();
    }

    @PostMapping("/logout")
    @com.yicore.common.security.RequirePermission
    public R<Void> logout(HttpServletRequest servletRequest, HttpServletResponse servletResponse) {
        String username = SecurityContext.currentUsername();
        try {
            authService.revokeSessions(username);
        } finally {
            // 无论吊销是否成功都清除浏览器 Cookie；吊销失败由异常处理器返回错误
            issueTokenCookie(null, servletRequest, servletResponse);
        }
        return R.ok();
    }

    private void issueTokenCookie(String token, HttpServletRequest request, HttpServletResponse response) {
        ResponseCookie cookie = ResponseCookie.from(TOKEN_COOKIE, token == null ? "" : token)
                .httpOnly(true)
                .sameSite("Strict")
                .secure(cookieSecure || request.isSecure())
                .path("/")
                .maxAge(token == null ? 0 : cookieMaxAgeSeconds)
                .build();
        response.addHeader("Set-Cookie", cookie.toString());
    }

    private static byte[] hash(String token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(
                    (token == null ? "" : token).getBytes(StandardCharsets.UTF_8));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }
}
