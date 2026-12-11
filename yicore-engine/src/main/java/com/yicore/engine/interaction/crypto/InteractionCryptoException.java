/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.crypto;

public final class InteractionCryptoException extends RuntimeException {

    public InteractionCryptoException(String message) {
        super(message);
    }

    public InteractionCryptoException(String message, Throwable cause) {
        super(message, cause);
    }
}
