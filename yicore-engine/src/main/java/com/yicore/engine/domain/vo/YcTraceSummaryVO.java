/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain.vo;

import lombok.Data;
@Data
public class YcTraceSummaryVO {

    private Long totalCount;

    private Long attentionCount;

    private Long failedCount;

    private Long slowCount;

    private Long abnormalCount;

    private Long slowThresholdMs;
}
