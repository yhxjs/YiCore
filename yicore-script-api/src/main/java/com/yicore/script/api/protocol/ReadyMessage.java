/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.api.protocol;

public record ReadyMessage(
        String type,
        int protocolVersion,
        String language,
        String workerId
) {
    public ReadyMessage {
        ScriptProtocol.requireType(type, ScriptProtocol.READY);
        ScriptProtocol.requireVersion(protocolVersion);
        language = ScriptProtocol.requireNonBlank(language, "language");
        workerId = ScriptProtocol.requireNonBlank(workerId, "workerId");
    }
}
