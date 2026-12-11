/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.ir;

public enum MergePolicy {
    REJECT,
    FIRST,
    LAST,
    LIST,
    SUM,
    MIN,
    MAX,
    CUSTOM
}
