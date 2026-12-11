/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.api.protocol;

import java.util.Map;

public record ExecuteMessage(
        String type,
        int protocolVersion,
        String requestId,
        String executionId,
        String nodeId,
        String language,
        String scriptCode,
        String version,
        String script,
        Map<String, Object> input,
        long timeoutMs,
        long maxOutputBytes
) {
    public ExecuteMessage {
        ScriptProtocol.requireType(type, ScriptProtocol.EXECUTE);
        ScriptProtocol.requireVersion(protocolVersion);
        requestId = ScriptProtocol.requireNonBlank(requestId, "requestId");
        executionId = ScriptProtocol.requireNonBlank(executionId, "executionId");
        nodeId = ScriptProtocol.requireNonBlank(nodeId, "nodeId");
        language = ScriptProtocol.requireNonBlank(language, "language");
        scriptCode = ScriptProtocol.requireNonBlank(scriptCode, "scriptCode");
        version = ScriptProtocol.requireNonBlank(version, "version");
        script = ScriptProtocol.requireNonNull(script, "script");
        input = ProtocolJsonValues.immutableMapCopy(
                ScriptProtocol.requireNonNull(input, "input")
        );
        timeoutMs = ScriptProtocol.requirePositive(timeoutMs, "timeoutMs");
        maxOutputBytes = ScriptProtocol.requirePositive(maxOutputBytes, "maxOutputBytes");
    }
}
