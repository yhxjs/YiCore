/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.http.transport;

public final class OutboundHttpTargetRejectedException extends IllegalArgumentException {

    public OutboundHttpTargetRejectedException() {
        super("Outbound HTTP target is not allowed");
    }

    OutboundHttpTargetRejectedException(Throwable cause) {
        super("Outbound HTTP target is not allowed", cause);
    }
}
