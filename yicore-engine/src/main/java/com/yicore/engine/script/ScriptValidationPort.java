/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.script;

/** Script source validation boundary implemented by the production host adapter. */
public interface ScriptValidationPort {
    ScriptValidationOutcome validate(String scriptCode, String version,
                                     String language, String source);
}
