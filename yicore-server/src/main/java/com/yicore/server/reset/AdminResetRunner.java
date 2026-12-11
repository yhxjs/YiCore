/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.reset;

import com.yicore.server.auth.AuthService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 启动参数 {@code --yicore-reset-admin} 时清空管理员并标记未初始化。
 * 需 {@code yicore.security.allow-reset-admin=true}，否则 exit 1。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class AdminResetRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AdminResetRunner.class);

    private final AuthService authService;

    @Value("${yicore.security.allow-reset-admin:false}")
    private boolean allowResetAdmin;

    public AdminResetRunner(AuthService authService) {
        this.authService = authService;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!hasResetFlag(args)) {
            return;
        }
        if (!allowResetAdmin) {
            log.error("拒绝执行 --yicore-reset-admin：yicore.security.allow-reset-admin=false（生产默认关闭）");
            System.exit(1);
            return;
        }
        log.warn("=======================================================");
        log.warn("  正在执行管理员重置 (--yicore-reset-admin)！");
        log.warn("  将删除全部 yc_user 及用户角色关系，并将 initialized 置为 false");
        log.warn("=======================================================");
        authService.wipeAdminAndUninitialize();
        log.warn("管理员已重置，系统标记为未初始化。进程将退出。");
        System.exit(0);
    }

    static boolean hasResetFlag(ApplicationArguments args) {
        if (args.containsOption("yicore-reset-admin")) {
            return true;
        }
        for (String raw : args.getSourceArgs()) {
            if ("--yicore-reset-admin".equals(raw) || raw.startsWith("--yicore-reset-admin=")) {
                return true;
            }
        }
        return false;
    }
}
