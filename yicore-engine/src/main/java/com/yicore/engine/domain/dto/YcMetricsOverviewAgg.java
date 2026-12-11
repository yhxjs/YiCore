/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain.dto;

import lombok.Data;

@Data
public class YcMetricsOverviewAgg {
    private Long totalCount;
    private Long successCount;
    private Long failCount;
    private Long runningCount;
    private Double avgDurationMs;
}
