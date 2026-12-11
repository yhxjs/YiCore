/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.context;

import java.util.Map;

public interface ExecutionContext extends MutableContext {
    ContextSnapshot snapshot();

    AutoCloseable pushScope(String namespace, Map<String, Object> values, boolean readOnly);

    Map<String, Object> output();
}
