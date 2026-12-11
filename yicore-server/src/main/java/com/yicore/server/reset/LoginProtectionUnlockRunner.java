/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.reset;

import com.yicore.server.auth.LoginProtectionUnlockService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;
import java.util.function.IntConsumer;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public final class LoginProtectionUnlockRunner implements ApplicationRunner {

    private static final String TARGET_OPTION = "yicore-unlock-login";
    private static final String REASON_OPTION = "yicore-unlock-login-reason";

    private final LoginProtectionUnlockService unlockService;
    private final boolean enabled;
    private final IntConsumer exit;

    @Autowired
    public LoginProtectionUnlockRunner(
            LoginProtectionUnlockService unlockService,
            @Value("${yicore.security.allow-login-protection-unlock:false}") boolean enabled) {
        this(unlockService, enabled, System::exit);
    }

    LoginProtectionUnlockRunner(
            LoginProtectionUnlockService unlockService,
            boolean enabled,
            IntConsumer exit) {
        this.unlockService = Objects.requireNonNull(unlockService, "unlockService");
        this.enabled = enabled;
        this.exit = Objects.requireNonNull(exit, "exit");
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!args.containsOption(TARGET_OPTION)) {
            return;
        }
        int status = 0;
        try {
            unlockService.unlockStartup(
                    optionValue(args, TARGET_OPTION),
                    optionValue(args, REASON_OPTION),
                    enabled);
        } catch (RuntimeException failure) {
            status = 1;
        }
        exit.accept(status);
    }

    private static String optionValue(ApplicationArguments args, String name) {
        List<String> values = args.getOptionValues(name);
        return values == null || values.isEmpty() ? null : values.get(0);
    }
}
