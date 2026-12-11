/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.trace;

@FunctionalInterface
public interface TraceSink {
    void accept(TraceEvent event);

    static TraceSink noop() {
        return event -> { };
    }
}
