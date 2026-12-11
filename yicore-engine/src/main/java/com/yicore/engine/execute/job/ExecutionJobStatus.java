/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute.job;

public enum ExecutionJobStatus {
    QUEUED,
    RUNNING,
    SUCCEEDED,
    FAILED,
    INDETERMINATE,
    CANCELLED
}
