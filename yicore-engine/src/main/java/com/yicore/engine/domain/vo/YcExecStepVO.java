/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain.vo;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.yicore.engine.web.JsonLongId;
import lombok.Data;

import java.util.Date;
@Data
public class YcExecStepVO {

    @JsonLongId
    private Long id;
    @JsonLongId
    private Long execId;
    private String traceId;
    private Integer stepOrder;
    private String nodeId;
    private String runtimeNodeId;
    private String nodeName;
    private String nodeType;
    private String eventType;
    private Integer attempt;
    private String chainCode;
    private String chainVersion;
    private String detailJson;
    private java.util.List<String> componentPath;
    private Integer success;
    private String errorMsg;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
    private Date startTime;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
    private Date endTime;

    private Long durationMs;
    private String contextSnapshot;
}
