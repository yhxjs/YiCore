/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.common.job;

public final class JobSyncResult {

    public static final String STATUS_SYNCED = "SYNCED";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_NONE = "NONE";

    private final boolean success;
    private final Long xxlJobId;
    private final String status;
    private final String message;

    private JobSyncResult(boolean success, Long xxlJobId, String status, String message) {
        this.success = success;
        this.xxlJobId = xxlJobId;
        this.status = status;
        this.message = message;
    }

    public static JobSyncResult synced(Long xxlJobId) {
        return new JobSyncResult(true, xxlJobId, STATUS_SYNCED, null);
    }

    public static JobSyncResult failed(String message) {
        return new JobSyncResult(false, null, STATUS_FAILED, message);
    }

    public static JobSyncResult failed(Long existingXxlJobId, String message) {
        return new JobSyncResult(false, existingXxlJobId, STATUS_FAILED, message);
    }

    public static JobSyncResult none() {
        return new JobSyncResult(true, null, STATUS_NONE, null);
    }

    public boolean isSuccess() {
        return success;
    }

    public Long getXxlJobId() {
        return xxlJobId;
    }

    public String getStatus() {
        return status;
    }

    public String getMessage() {
        return message;
    }
}
