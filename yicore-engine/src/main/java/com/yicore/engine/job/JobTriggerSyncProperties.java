/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.job;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "yicore.job.sync")
public class JobTriggerSyncProperties {

    public static final String PENDING = "PENDING";
    public static final String SYNCING = "SYNCING";
    public static final String SYNCED = "SYNCED";
    public static final String FAILED = "FAILED";

    private Duration reconcileDelay = Duration.ofSeconds(30);
    private Duration claimTimeout = Duration.ofSeconds(60);
    private int batchSize = 100;

    public Duration getReconcileDelay() {
        return reconcileDelay;
    }

    public void setReconcileDelay(Duration reconcileDelay) {
        this.reconcileDelay = reconcileDelay;
    }

    public Duration getClaimTimeout() {
        return claimTimeout;
    }

    public void setClaimTimeout(Duration claimTimeout) {
        this.claimTimeout = claimTimeout;
    }

    public int getBatchSize() {
        return batchSize;
    }

    public void setBatchSize(int batchSize) {
        this.batchSize = batchSize;
    }
}
