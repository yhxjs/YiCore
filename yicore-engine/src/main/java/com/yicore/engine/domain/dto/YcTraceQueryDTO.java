/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain.dto;

import com.yicore.common.web.PageQuery;
import lombok.Data;
import lombok.EqualsAndHashCode;
import org.springframework.format.annotation.DateTimeFormat;

import java.util.Date;

@EqualsAndHashCode(callSuper = true)
@Data
public class YcTraceQueryDTO extends PageQuery {

    private String traceId;
    private String chainName;

    /** 1成功 0失败 */
    private Integer success;

    private TraceAttentionType attentionType;

    private TraceSortMode sortMode;

    /** 操作人名称（模糊） */
    private String operatorName;

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    private Date startTimeFrom;

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    private Date startTimeTo;
}
