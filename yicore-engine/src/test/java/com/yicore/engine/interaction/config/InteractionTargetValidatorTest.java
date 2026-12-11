/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.config;

import com.yicore.engine.exception.EnginePlatformException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InteractionTargetValidatorTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "https://evil.example.com/hook",
            "//evil.example.com/hook",
            "api/hook",
            "/api/hook?x=1",
            "/api/hook#part",
            "/api\\hook",
            "/api/../hook",
            "/api/%2e%2e/hook",
            "/api/%252e%252e/hook"
    })
    void rejectsUnsafeCallbackPaths(String path) {
        assertThatThrownBy(() -> InteractionTargetValidator.validatePath(path))
                .isInstanceOf(EnginePlatformException.class);
    }

    @Test
    void acceptsAbsoluteApiPathWithoutChangingIt() {
        assertThat(InteractionTargetValidator.validatePath("/api/v1/callback/order-result"))
                .isEqualTo("/api/v1/callback/order-result");
    }
}
