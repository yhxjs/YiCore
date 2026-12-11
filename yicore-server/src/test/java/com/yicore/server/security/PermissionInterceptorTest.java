/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.security;

import com.yicore.common.exception.BizException;
import com.yicore.common.security.LoginUser;
import com.yicore.common.security.RequirePermission;
import com.yicore.common.security.SecurityContext;
import com.yicore.engine.controller.YcTraceController;
import com.yicore.engine.controller.YcWebhookController;
import com.yicore.server.auth.AuthController;
import com.yicore.server.system.SessionController;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.HandlerMethod;

import java.lang.reflect.Method;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class PermissionInterceptorTest {
    private final PermissionInterceptor interceptor = new PermissionInterceptor();

    @AfterEach
    void clearIdentity() {
        SecurityContext.clear();
    }

    @Test
    void rejectsUnauthenticatedAndMissingOperationPermission() throws Exception {
        assertEquals(401, denied(Operations.class, "read").getCode());
        identity(false, false);
        assertEquals(403, denied(Operations.class, "read").getCode());
        identity(false, false, "flow:read");
        assertTrue(call(Operations.class, "read"));
    }

    @Test
    void methodPermissionOverridesClassAndSuperAdminStillNeedsRegisteredApi() throws Exception {
        identity(false, false, "flow:read");
        assertEquals(403, denied(Operations.class, "publish").getCode());
        identity(false, false, "flow:publish");
        assertTrue(call(Operations.class, "publish"));
        identity(true, false);
        assertTrue(call(Operations.class, "publish"));
        assertEquals(403, denied(Unregistered.class, "read").getCode());
    }

    @Test
    void publicTraceDetailRequiresReadPermissionWithoutRequiringInternalAccess() throws Exception {
        assertEquals(401, denied(YcTraceController.class, "detail").getCode());
        identity(false, false, "trace:read");
        assertTrue(call(YcTraceController.class, "list"));
        assertTrue(call(YcTraceController.class, "summary"));
        assertTrue(call(YcTraceController.class, "detail"));
        identity(false, false, "trace:internal:read");
        assertEquals(403, denied(YcTraceController.class, "detail").getCode());
        identity(false, false);
        assertEquals(403, denied(YcTraceController.class, "detail").getCode());
    }

    @Test
    void initialPasswordBlocksBusinessOperationsButAllowsSessionAndLogout() throws Exception {
        identity(true, true);
        assertEquals(403, denied(Operations.class, "read").getCode());
        assertTrue(call(SessionController.class, "me"));
        assertTrue(call(SessionController.class, "changePassword"));
        assertTrue(call(AuthController.class, "logout"));
        assertTrue(call(AuthController.class, "refresh"));
    }

    @Test
    void bootstrapAndConsumerAuthenticationKeepTheirOwnBoundaries() throws Exception {
        assertTrue(call(AuthController.class, "status"));
        assertTrue(call(AuthController.class, "init"));
        assertTrue(call(AuthController.class, "login"));
        assertTrue(call(YcWebhookController.class, "trigger"));
        assertTrue(call(com.yicore.engine.gateway.GatewayRpcController.class, "rpc"));
        assertEquals(401, denied(SessionController.class, "me").getCode());
        assertEquals(401, denied(AuthController.class, "refresh").getCode());
    }

    @Test
    void everyManagementApiDeclaresAnOperationPermission() throws Exception {
        var scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
        int checked = 0;
        for (String root : Set.of("com.yicore.engine", "com.yicore.server")) {
            for (var bean : scanner.findCandidateComponents(root)) {
                Class<?> type = Class.forName(bean.getBeanClassName());
                Class<?> anchor = root.endsWith("engine") ? YcWebhookController.class : AuthController.class;
                if (!type.getProtectionDomain().getCodeSource().getLocation().equals(
                        anchor.getProtectionDomain().getCodeSource().getLocation())) continue;
                if (type == YcWebhookController.class
                        || type == com.yicore.engine.gateway.GatewayRpcController.class) continue;
                for (Method method : type.getDeclaredMethods()) {
                    if (!AnnotatedElementUtils.hasAnnotation(method, RequestMapping.class)) continue;
                    if (type == AuthController.class && Set.of("status", "init", "login").contains(method.getName())) continue;
                    assertTrue(AnnotatedElementUtils.hasAnnotation(method, RequirePermission.class)
                                    || AnnotatedElementUtils.hasAnnotation(type, RequirePermission.class),
                            type.getName() + "#" + method.getName());
                    checked++;
                }
            }
        }
        assertTrue(checked > 70, "应扫描真实管理接口");
    }

    private BizException denied(Class<?> type, String method) {
        return assertThrows(BizException.class, () -> call(type, method));
    }

    private boolean call(Class<?> type, String name) throws Exception {
        Method method = java.util.Arrays.stream(type.getDeclaredMethods())
                .filter(m -> m.getName().equals(name)).findFirst().orElseThrow();
        return interceptor.preHandle(new MockHttpServletRequest(), new MockHttpServletResponse(),
                new HandlerMethod(mock(type), method));
    }

    private void identity(boolean superAdmin, boolean mustChange, String... permissions) {
        var user = new LoginUser(); user.setTenantId(1L);
        user.setUserId(1L);
        user.setSuperAdmin(superAdmin);
        user.setMustChangePassword(mustChange);
        user.setPermissions(Set.of(permissions));
        SecurityContext.set(user);
    }

    @RequirePermission("flow:read")
    static class Operations {
        public void read() { }
        @RequirePermission("flow:publish")
        public void publish() { }
    }

    static class Unregistered {
        public void read() { }
    }
}
