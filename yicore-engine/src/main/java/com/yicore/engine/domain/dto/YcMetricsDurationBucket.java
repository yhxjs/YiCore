/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain.dto;

import lombok.Data;

/** 数据库耗时直方图的一行；groupKey 用于链或节点分组。 */
@Data
public class YcMetricsDurationBucket {
    private String groupKey;
    private Long durationBucket;
    private Long bucketCount;
}
