/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.security;

import com.yicore.common.exception.BizException;
import com.yicore.common.security.LoginUser;
import com.yicore.common.security.SecurityContext;
import com.yicore.common.web.TraceIdUtil;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;

/**
 * 对 /api/* 校验 Bearer JWT；白名单路径放行。
 */
public class JwtAuthFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(JwtAuthFilter.class);
    // 公开路径清单仅适用于 FilterConfig 注册的 /api/* 范围。
    private static final Set<String> EXACT_SKIP = Set.of(
            "/api/auth/status",
            "/api/auth/init",
            "/api/auth/login",
            "/api/gateway/rpc"
    );

    private final JwtService jwtService;
    private final AdminTokenValidator adminTokenValidator;

    public JwtAuthFilter(JwtService jwtService, AdminTokenValidator adminTokenValidator) {
        this.jwtService = jwtService;
        this.adminTokenValidator = adminTokenValidator;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        // CORS 预检不带 Authorization，直接放行（由 CorsFilter 处理响应头）
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            filterChain.doFilter(request, response);
            return;
        }
        // 依据容器归一化后的路径鉴权，防止路径穿越命中公开前缀。
        String path = normalizedPath(request);
        if (shouldSkip(path)) {
            filterChain.doFilter(request, response);
            return;
        }
        // 浏览器端走 HttpOnly Cookie；程序化客户端走 Authorization Bearer 头。
        // 头优先：两者同时存在时以显式凭证为准。
        String token = SessionCredentials.resolveToken(request);
        if (token == null) {
            SessionCredentials.clearInvalidCookie(request, response);
            writeUnauthorized(response, "未登录");
            return;
        }

        LoginUser user;
        try {
            user = jwtService.validateToken(token, adminTokenValidator);
        } catch (BizException e) {
            if (e.getCode() == HttpServletResponse.SC_UNAUTHORIZED) {
                SessionCredentials.clearInvalidCookie(request, response);
                writeUnauthorized(response, e.getMessage());
            } else {
                writeUnavailable(response);
            }
            return;
        } catch (Exception e) {
            String traceId = TraceIdUtil.getOrCreate();
            log.error("admin token validation failed, traceId={}", traceId, e);
            writeUnavailable(response);
            return;
        }

        SecurityContext.set(user);
        try {
            filterChain.doFilter(request, response);
        } finally {
            SecurityContext.clear();
        }
    }

    /** 容器映射/归一化后的路径（getServletPath）；为空时退回 requestURI。 */
    private static String normalizedPath(HttpServletRequest request) {
        String servletPath = request.getServletPath();
        return servletPath == null || servletPath.isEmpty()
                ? request.getRequestURI()
                : servletPath;
    }

    static boolean shouldSkip(String path) {
        if (path == null) {
            return false;
        }
        if (EXACT_SKIP.contains(path)) {
            return true;
        }
        return path.startsWith("/api/webhook/");
    }

    private static void writeUnauthorized(HttpServletResponse response, String msg) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        String safe = msg == null ? "未登录" : msg.replace("\"", "'");
        response.getWriter().write("{\"code\":401,\"msg\":\"" + safe + "\",\"data\":null}");
    }

    private static void writeUnavailable(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write("{\"code\":503,\"msg\":\"认证服务暂时不可用\",\"data\":null,\"traceId\":\""
                + TraceIdUtil.getOrCreate() + "\"}");
    }
}
