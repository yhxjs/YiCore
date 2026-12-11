/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.auth;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.composite.CompositeMeterRegistry;
import org.springframework.stereotype.Component;

import java.util.Objects;

@Component
final class LoginProtectionMetrics {

    enum Scope {
        ACCOUNT("account"),
        ADDRESS("address"),
        DEVICE("device"),
        SESSION("session");

        private final String tag;

        Scope(String tag) {
            this.tag = tag;
        }
    }

    enum Risk {
        ELEVATED("elevated"),
        HIGH("high");

        private final String tag;

        Risk(String tag) {
            this.tag = tag;
        }
    }

    enum UnlockChannel {
        API("api"),
        STARTUP("startup");

        private final String tag;

        UnlockChannel(String tag) {
            this.tag = tag;
        }

        String tag() {
            return tag;
        }
    }

    enum UnlockOutcome {
        SUCCESS("success"),
        FAILURE("failure");

        private final String tag;

        UnlockOutcome(String tag) {
            this.tag = tag;
        }

        String tag() {
            return tag;
        }
    }

    private final MeterRegistry registry;

    LoginProtectionMetrics(MeterRegistry registry) {
        this.registry = Objects.requireNonNull(registry, "registry");
    }

    static LoginProtectionMetrics noop() {
        return new LoginProtectionMetrics(new CompositeMeterRegistry());
    }

    void failure(Scope scope) {
        registry.counter("yicore.auth.login.failures", "scope", scope.tag).increment();
    }

    void blocked(Scope scope) {
        registry.counter("yicore.auth.login.blocks", "scope", scope.tag).increment();
    }

    void riskTransition(Risk risk) {
        registry.counter(
                "yicore.auth.login.risk.transitions", "level", risk.tag).increment();
    }

    void unlock(UnlockChannel channel, UnlockOutcome outcome) {
        registry.counter(
                "yicore.auth.login.unlocks",
                "channel", channel.tag,
                "outcome", outcome.tag).increment();
    }
}
