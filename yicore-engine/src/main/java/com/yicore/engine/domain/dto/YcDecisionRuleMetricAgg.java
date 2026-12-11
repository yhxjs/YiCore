/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain.dto;

import lombok.Data;

@Data
public class YcDecisionRuleMetricAgg {
    private String chainCode;
    private String chainVersion;
    private String nodeId;
    private String nodeName;
    private String ruleId;
    private String resultCode;
    private String hitPolicy;
    private Long matchedCount;
    private Long selectedCount;
    private Long evaluationCount;
}
