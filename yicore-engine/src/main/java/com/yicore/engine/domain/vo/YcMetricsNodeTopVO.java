/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain.vo;

import lombok.Data;
@Data
public class YcMetricsNodeTopVO {

    /** 节点所属链；跨版本汇总同一逻辑节点。 */
    private String chainCode;

    private String nodeId;

    /** 展示用，取组内任意非空 */
    private String nodeName;

    private String nodeType;

    private Long failCount;

    /** 该节点出现次数（step 行数） */
    private Long totalCount;

    private Double failRate;

    private Double avgDurationMs;

    private Long p95DurationMs;

    /** P95 是否使用对数桶近似。 */
    private Boolean percentileApproximate;
}
