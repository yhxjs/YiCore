/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain.dto;

import lombok.Data;

@Data
public class YcMetricsTrendAgg {
    private Long bucketIndex;
    private Long totalCount;
    private Long successCount;
    private Long failCount;
    private Double avgDurationMs;
}
