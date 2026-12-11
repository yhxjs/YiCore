/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.worker;

import java.util.Map;

public interface LanguageExecutor {
    Object execute(String script, Map<String, Object> input) throws WorkerScriptFailure;

    void validate(String script) throws WorkerScriptFailure;
}
