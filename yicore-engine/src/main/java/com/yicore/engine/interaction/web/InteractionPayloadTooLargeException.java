/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.web;

public final class InteractionPayloadTooLargeException extends RuntimeException {

    public InteractionPayloadTooLargeException() {
        super("请求体过大");
    }
}
