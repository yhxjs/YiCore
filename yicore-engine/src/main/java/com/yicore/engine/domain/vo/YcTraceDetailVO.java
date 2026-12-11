/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain.vo;

import lombok.Data;
import lombok.EqualsAndHashCode;

import java.util.List;

@EqualsAndHashCode(callSuper = true)
@Data
public class YcTraceDetailVO extends YcExecLogVO {

    private String chainCode;
    private String errorStack;
    private List<YcExecStepVO> steps;
    private List<YcTraceGraphVO> graphs = List.of();
    private long stepTotal;
    private boolean hasMore;
}
