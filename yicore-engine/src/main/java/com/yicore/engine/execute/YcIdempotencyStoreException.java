/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute;

/** Indicates that the idempotency state could not be read or reserved. */
public final class YcIdempotencyStoreException extends RuntimeException {
    public YcIdempotencyStoreException(String message, Throwable cause) {
        super(message, cause);
    }
}
