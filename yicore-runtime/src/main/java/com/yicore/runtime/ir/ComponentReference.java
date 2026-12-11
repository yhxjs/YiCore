/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.ir;

/** Public asset identity. Implementation and schemas are resolved by the trusted compiler port. */
public record ComponentReference(String code, String version) { }
