/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.web;

public class InteractionAuthenticationException extends RuntimeException {
    // 非 final：InteractionNonceConflictException（nonce 冲突的专属语义）需要继承本类。

    public InteractionAuthenticationException() {
        super("交互认证失败");
    }

    public InteractionAuthenticationException(Throwable cause) {
        super("交互认证失败", cause);
    }
}
