/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain.vo;

import lombok.Data;

import java.util.List;
@Data
public class YcDebugResultVO {

    private String traceId;
    private String chainCode;
    private String chainVersion;
    private String compiledHash;
    private String traceStatus;
    private Long lastEventSequence;
    private String executionStatus;
    private Boolean success;
    private Long durationMs;
    private String message;
    private Object data;
    private List<YcExecStepVO> steps;
}
