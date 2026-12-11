/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.api.protocol;

public record ValidateMessage(
        String type,
        int protocolVersion,
        String requestId,
        String language,
        String scriptCode,
        String version,
        String script
) {
    public ValidateMessage {
        ScriptProtocol.requireType(type, ScriptProtocol.VALIDATE);
        ScriptProtocol.requireVersion(protocolVersion);
        requestId = ScriptProtocol.requireNonBlank(requestId, "requestId");
        language = ScriptProtocol.requireNonBlank(language, "language");
        scriptCode = ScriptProtocol.requireNonBlank(scriptCode, "scriptCode");
        version = ScriptProtocol.requireNonBlank(version, "version");
        script = ScriptProtocol.requireNonNull(script, "script");
    }
}
