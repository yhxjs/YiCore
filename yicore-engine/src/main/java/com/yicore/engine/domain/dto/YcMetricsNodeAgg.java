/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain.dto;

import lombok.Data;

@Data
public class YcMetricsNodeAgg {
    /** 所属链与节点的复合分组键，只在指标查询内部传递。 */
    private String nodeKey;
    private String chainCode;
    private String nodeId;
    private String nodeName;
    private String nodeType;
    private Long totalCount;
    private Long failCount;
    private Double avgDurationMs;
}
