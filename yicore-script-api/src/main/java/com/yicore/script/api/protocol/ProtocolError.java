/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.api.protocol;

import java.util.Map;

public record ProtocolError(
        String code,
        String message,
        boolean retryable,
        Map<String, Object> details
) {
    public ProtocolError {
        code = ScriptProtocol.requireNonBlank(code, "code");
        if (!ScriptProtocolErrorCodes.isKnown(code)) {
            throw new IllegalArgumentException("code must be a known script protocol error code");
        }
        message = ScriptProtocol.requireNonBlank(message, "message");
        details = ProtocolJsonValues.immutableMapCopy(
                ScriptProtocol.requireNonNull(details, "details")
        );
    }
}
