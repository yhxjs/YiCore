/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

final class HaltSignal extends ControlSignal {
    private final boolean successful;
    private final String sourceNodeId;
    private final String haltMessage;

    HaltSignal(boolean successful, String haltMessage) {
        this(successful, null, haltMessage);
    }

    HaltSignal(boolean successful, String sourceNodeId, String haltMessage) {
        super("Halt control signal");
        this.successful = successful;
        this.sourceNodeId = sourceNodeId;
        this.haltMessage = haltMessage;
    }

    boolean successful() {
        return successful;
    }

    String sourceNodeId() {
        return sourceNodeId;
    }

    String haltMessage() {
        return haltMessage;
    }
}
