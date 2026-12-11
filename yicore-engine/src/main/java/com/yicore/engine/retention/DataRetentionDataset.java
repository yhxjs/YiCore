/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.retention;

public enum DataRetentionDataset {
    EXEC_STEP("exec_step"),
    CALLBACK_DELIVERY("callback_delivery"),
    EXECUTION_JOB("execution_job"),
    EXEC_LOG("exec_log"),
    AUDIT_LOG("audit_log");

    private final String metricTag;

    DataRetentionDataset(String metricTag) {
        this.metricTag = metricTag;
    }

    public String metricTag() {
        return metricTag;
    }
}
