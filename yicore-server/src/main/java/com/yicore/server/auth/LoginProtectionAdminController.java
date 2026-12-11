/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.auth;

import com.yicore.common.security.SecurityContext;
import com.yicore.common.web.R;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@com.yicore.common.security.RequirePermission("system:login:unlock")
@RequestMapping("/api/auth/login-protection")
public final class LoginProtectionAdminController {

    private final LoginProtectionUnlockService unlockService;
    private final TrustedProxyClientAddressResolver clientAddressResolver;

    public LoginProtectionAdminController(
            LoginProtectionUnlockService unlockService,
            TrustedProxyClientAddressResolver clientAddressResolver) {
        this.unlockService = unlockService;
        this.clientAddressResolver = clientAddressResolver;
    }

    @PostMapping("/unlock")
    public R<Void> unlock(
            @RequestBody UnlockRequest request,
            HttpServletRequest servletRequest) {
        com.yicore.common.security.TenantGuard.requirePlatform();
        unlockService.unlockApi(
                SecurityContext.currentUsername(),
                clientAddressResolver.resolve(servletRequest),
                request.reason());
        return R.ok();
    }

    public record UnlockRequest(String reason) {
    }
}
