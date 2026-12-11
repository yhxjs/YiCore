/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.component;

public sealed interface ComponentResult permits ValueResult, BooleanResult, SwitchResult, VoidResult {
}
