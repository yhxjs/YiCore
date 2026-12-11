/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.ir;

public record UiTextAnnotation(
        String id,
        String text,
        UiPosition position,
        String scopeOwnerNodeId
) {
}
