/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain.vo;

import lombok.Data;
@Data
public class YcMetricsOverviewVO {

    /** 含运行中 */
    private Long totalCount;

    private Long successCount;

    private Long failCount;

    /** success IS NULL */
    private Long runningCount;

    /** 0~100 保留 1 位；分母 0 时 null */
    private Double successRate;

    /** 已结束样本平均耗时 ms */
    private Double avgDurationMs;

    private Long p50DurationMs;

    private Long p95DurationMs;

    private Long p99DurationMs;

    /** 参与分位计算的全部已结束执行数。 */
    private Long sampleSize;

    /** 耗时超过 1000 ms 时是否使用约 1% 宽度的对数桶。 */
    private Boolean percentileApproximate;
}
