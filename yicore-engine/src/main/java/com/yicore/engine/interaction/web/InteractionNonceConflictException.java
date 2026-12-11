/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.web;

/**
 * Nonce 冲突：签名有效但该 nonce 已被消费。reserveNonce 先于解密执行（fail-closed），
 * 因此密钥轮换窗口内"同一信封解密失败后原样重试"也会落到这里——与笼统的认证失败
 * 区分开，便于对接方判断应生成新 nonce 而不是排查签名/密钥。
 */
public final class InteractionNonceConflictException extends InteractionAuthenticationException {

    public static final String MESSAGE =
            "交互认证失败：nonce 已被使用，同一加密信封不可重放，重试请生成新 nonce";

    public InteractionNonceConflictException(Throwable cause) {
        super(cause);
    }

    @Override
    public String getMessage() {
        return MESSAGE;
    }
}
