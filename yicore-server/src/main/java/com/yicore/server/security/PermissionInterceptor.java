/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.security;

import com.yicore.common.exception.BizException;
import com.yicore.common.security.PermissionGuard;
import com.yicore.common.security.RequirePermission;
import com.yicore.engine.controller.YcWebhookController;
import com.yicore.server.auth.AuthController;
import com.yicore.server.system.SessionController;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.Set;

/** 对已解析的控制器方法授权，未知管理 API 默认拒绝，避免 URL 字符串绕过。 */
@Component
public class PermissionInterceptor implements HandlerInterceptor {
    private static final Set<String> PUBLIC_AUTH = Set.of("status", "init", "login");

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod method)) return true;
        if (method.getBeanType() == AuthController.class
                && PUBLIC_AUTH.contains(method.getMethod().getName())) return true;
        // Webhook retains its independently verified consumer identity and encrypted envelope.
        if (method.getBeanType() == YcWebhookController.class) return true;
        if (method.getBeanType() == com.yicore.engine.gateway.GatewayRpcController.class) return true;
        var user = PermissionGuard.requireUser();
        boolean sessionOperation = method.getBeanType() == SessionController.class
                || method.getBeanType() == AuthController.class
                && Set.of("logout", "refresh").contains(method.getMethod().getName());
        if (user.isMustChangePassword() && !sessionOperation) {
            throw new BizException(BizException.FORBIDDEN, "请先修改初始密码");
        }
        RequirePermission permission = AnnotatedElementUtils.findMergedAnnotation(
                method.getMethod(), RequirePermission.class);
        if (permission == null) permission = AnnotatedElementUtils.findMergedAnnotation(
                method.getBeanType(), RequirePermission.class);
        if (permission == null) throw new BizException(BizException.FORBIDDEN, "接口未配置访问权限");
        PermissionGuard.require(permission.value());
        return true;
    }
}
