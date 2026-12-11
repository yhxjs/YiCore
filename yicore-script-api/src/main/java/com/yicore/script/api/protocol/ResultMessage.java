/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.api.protocol;

public record ResultMessage(
        String type,
        int protocolVersion,
        String requestId,
        String executionId,
        boolean success,
        Object output,
        ProtocolError error
) {
    public ResultMessage {
        ScriptProtocol.requireType(type, ScriptProtocol.RESULT);
        ScriptProtocol.requireVersion(protocolVersion);
        requestId = ScriptProtocol.requireNonBlank(requestId, "requestId");
        executionId = ScriptProtocol.requireNonBlank(executionId, "executionId");
        if (success) {
            if (error != null) {
                throw new IllegalArgumentException("successful result must not contain error");
            }
            output = ProtocolJsonValues.immutableCopy(output);
        } else {
            if (output != null || error == null) {
                throw new IllegalArgumentException("failed result must contain only error");
            }
        }
    }

    public static ResultMessage success(String requestId, String executionId, Object output) {
        return new ResultMessage(
                ScriptProtocol.RESULT,
                ScriptProtocol.VERSION,
                requestId,
                executionId,
                true,
                output,
                null
        );
    }

    public static ResultMessage failure(String requestId, String executionId, ProtocolError error) {
        return new ResultMessage(
                ScriptProtocol.RESULT,
                ScriptProtocol.VERSION,
                requestId,
                executionId,
                false,
                null,
                error
        );
    }
}
