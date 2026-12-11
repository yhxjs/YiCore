/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.api.protocol;

public record ValidationResultMessage(
        String type,
        int protocolVersion,
        String requestId,
        boolean success,
        ProtocolError error
) {
    public ValidationResultMessage {
        ScriptProtocol.requireType(type, ScriptProtocol.VALIDATION_RESULT);
        ScriptProtocol.requireVersion(protocolVersion);
        requestId = ScriptProtocol.requireNonBlank(requestId, "requestId");
        if (success && error != null) {
            throw new IllegalArgumentException("successful validation must not contain error");
        }
        if (!success && error == null) {
            throw new IllegalArgumentException("failed validation must contain error");
        }
        if (error != null
                && !ScriptProtocolErrorCodes.COMPILE.equals(error.code())
                && !ScriptProtocolErrorCodes.PROTOCOL.equals(error.code())) {
            throw new IllegalArgumentException("validation error must be compile or protocol");
        }
    }

    public static ValidationResultMessage success(String requestId) {
        return new ValidationResultMessage(
                ScriptProtocol.VALIDATION_RESULT,
                ScriptProtocol.VERSION,
                requestId,
                true,
                null
        );
    }

    public static ValidationResultMessage failure(String requestId, ProtocolError error) {
        return new ValidationResultMessage(
                ScriptProtocol.VALIDATION_RESULT,
                ScriptProtocol.VERSION,
                requestId,
                false,
                error
        );
    }
}
