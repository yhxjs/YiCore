/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.crypto;

import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;

import java.util.Locale;

public enum InteractionCryptoSuite {
    RSA_AES,
    SM2_SM4;

    public static InteractionCryptoSuite of(String value) {
        if (value == null || value.isBlank()) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST, "cryptoSuite 不能为空");
        }
        try {
            return valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new EnginePlatformException(
                    EngineErrorCode.INVALID_REQUEST,
                    "cryptoSuite 仅支持 RSA_AES 或 SM2_SM4",
                    exception);
        }
    }
}
