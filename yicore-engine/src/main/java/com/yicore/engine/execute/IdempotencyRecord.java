/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute;

import lombok.Data;

import java.io.Serializable;

/**
 * 幂等快照：pending / 终态均可。
 */
@Data
public class IdempotencyRecord implements Serializable {

    private static final long serialVersionUID = 1L;

    private String traceId;
    private Long execId;
    private String status;
    private Boolean success;
    private String message;
    private Long durationMs;
    private String chainName;
}
