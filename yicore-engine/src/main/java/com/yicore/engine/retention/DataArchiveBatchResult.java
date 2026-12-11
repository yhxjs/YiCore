/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.retention;

public record DataArchiveBatchResult(int archivedRows, int cleanedRows) {

    public static final DataArchiveBatchResult EMPTY = new DataArchiveBatchResult(0, 0);
}
