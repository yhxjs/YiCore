/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain.dto;

import lombok.Data;

@Data
public class YcTraceSummaryAgg {

    private Long totalCount;

    private Long attentionCount;

    private Long failedCount;

    private Long slowCount;

    private Long abnormalCount;
}
