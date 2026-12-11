/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.ir;

public record ScriptReference(
        String scriptCode,
        String version,
        String functionLibraryVersion
) {
}
