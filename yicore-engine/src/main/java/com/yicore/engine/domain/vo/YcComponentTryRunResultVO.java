/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain.vo;

import lombok.Data;

import java.util.Map;

@Data
public class YcComponentTryRunResultVO {
    private boolean success;
    private Long durationMs;
    private String message;
    private String errorMsg;
    private Map<String, Object> contextBefore;
    private Map<String, Object> contextAfter;
}
