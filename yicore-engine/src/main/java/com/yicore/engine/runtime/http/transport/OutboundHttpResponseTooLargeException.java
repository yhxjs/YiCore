/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.http.transport;

import java.io.IOException;

public final class OutboundHttpResponseTooLargeException extends IOException {

    OutboundHttpResponseTooLargeException(int limit, long observedBytes) {
        super("HTTP response exceeds maxResponseBytes=" + limit
                + ", observed=" + observedBytes);
    }
}
