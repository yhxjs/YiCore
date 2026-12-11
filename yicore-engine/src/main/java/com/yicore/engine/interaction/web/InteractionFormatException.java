/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.web;

public final class InteractionFormatException extends RuntimeException {

    public InteractionFormatException() {
        super("请求格式错误");
    }

    public InteractionFormatException(Throwable cause) {
        super("请求格式错误", cause);
    }
}
