/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.ir;

public record IrDocument(
        String schemaVersion,
        ChainDefinition chain,
        ExecutionLimits limits,
        UiMetadata ui
) {
    public IrDocument {
        limits = limits == null ? ExecutionLimits.defaults() : limits;
        ui = ui == null ? UiMetadata.empty() : ui;
    }
}
