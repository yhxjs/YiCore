/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain.vo;

import lombok.Data;
@Data
public class YcMetricsChainTopVO {

    private String chainName;

    private Long totalCount;

    private Long successCount;

    private Long failCount;

    private Double successRate;

    private Double avgDurationMs;

    /** 样本少或过大时可为 null */
    private Long p95DurationMs;

    /** P95 是否使用对数桶近似。 */
    private Boolean percentileApproximate;
}
