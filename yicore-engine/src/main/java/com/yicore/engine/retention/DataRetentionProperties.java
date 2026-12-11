/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.retention;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.validation.annotation.Validated;

import java.time.DateTimeException;
import java.time.ZoneId;

@Data
@Validated
@ConfigurationProperties(prefix = "yicore.data-retention")
public class DataRetentionProperties {
    private boolean enabled = true;
    @NotBlank
    private String cron = "0 */10 * * * *";
    @NotBlank
    private String zone = "Asia/Shanghai";
    @Positive
    private int batchSize = 500;
    @Positive
    private int maxBatchesPerDataset = 20;
    @Positive
    private int troubleshootingHotDays = 14;
    @Positive
    private int businessHotDays = 30;
    @Min(31)
    private int auditHotDays = 90;
    /**
     * 归档表月度分区维护（ArchivePartitionMaintenanceWorker）：默认每月 2 日 03:00，
     * 提前一个整月把下下月的 p_YYYYMM 分区从 p_future 中划分出来。
     */
    @NotBlank
    private String partitionCron = "0 0 3 2 * *";
    /**
     * 归档分区可选保留期（月）：>0 时月度维护任务将 DROP 月份早于"当前月 - 保留月数"
     * 的 p_YYYYMM 分区（永不触碰 p_future）；默认 0 = 关闭，归档分区永久保留
     * （README 的"永久归档"承诺不变，需回收存储时显式开启）。
     */
    @Min(0)
    private int archivePartitionRetentionMonths = 0;

    @AssertTrue(message = "cron must be a valid Spring cron expression")
    public boolean isCronValid() {
        if (cron == null || cron.isBlank()) {
            return false;
        }
        try {
            CronExpression.parse(cron);
            return true;
        } catch (IllegalArgumentException failure) {
            return false;
        }
    }

    @AssertTrue(message = "partitionCron must be a valid Spring cron expression")
    public boolean isPartitionCronValid() {
        if (partitionCron == null || partitionCron.isBlank()) {
            return false;
        }
        try {
            CronExpression.parse(partitionCron);
            return true;
        } catch (IllegalArgumentException failure) {
            return false;
        }
    }

    @AssertTrue(message = "zone must be a valid time zone")
    public boolean isZoneValid() {
        if (zone == null || zone.isBlank()) {
            return false;
        }
        try {
            ZoneId.of(zone);
            return true;
        } catch (DateTimeException failure) {
            return false;
        }
    }

    public int hotDays(DataRetentionDataset dataset) {
        return switch (dataset) {
            case EXEC_STEP -> troubleshootingHotDays;
            case EXECUTION_JOB -> businessHotDays;
            case CALLBACK_DELIVERY, EXEC_LOG, AUDIT_LOG -> auditHotDays;
        };
    }
}
