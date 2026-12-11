/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.web;

public final class InteractionResponseException extends RuntimeException {

    public InteractionResponseException(Throwable cause) {
        super("交互响应失败", cause);
    }
}
