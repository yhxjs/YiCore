/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain.dto;

import lombok.Data;
import org.springframework.format.annotation.DateTimeFormat;

import java.util.Date;

@Data
public class YcTraceSummaryQueryDTO {

    private String traceId;

    private String chainName;

    private String operatorName;

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    private Date startTimeFrom;

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    private Date startTimeTo;
}
