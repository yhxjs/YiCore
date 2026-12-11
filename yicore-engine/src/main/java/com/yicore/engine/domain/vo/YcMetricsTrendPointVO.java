/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain.vo;

import lombok.Data;

@Data
public class YcMetricsTrendPointVO {

    /** 桶起点 yyyy-MM-dd HH:mm:ss 或 yyyy-MM-dd */
    private String bucketStart;

    private Long totalCount;

    private Long successCount;

    private Long failCount;

    private Double successRate;

    private Double avgDurationMs;
}
