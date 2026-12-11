/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain.vo;

public record YcDecisionRuleMetricVO(String chainCode, String chainVersion, String nodeId, String nodeName,
        String ruleId, String resultCode, String hitPolicy, long matchedCount, long selectedCount,
        long evaluationCount, Double hitRate) { }
