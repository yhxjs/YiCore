/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.component;

public interface RuntimeComponent {
    String code();

    ComponentKind kind();

    ComponentContract contract();

    /**
     * Executes one component attempt. Implementations must cooperate with cancellation by checking
     * {@link ComponentRequest#cancellation()} and by responding to thread interruption. Java cannot
     * forcibly terminate arbitrary component code that ignores both signals.
     */
    ComponentResult execute(ComponentRequest request) throws Exception;
}
