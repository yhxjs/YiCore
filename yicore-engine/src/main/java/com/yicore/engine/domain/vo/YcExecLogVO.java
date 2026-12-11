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
public class YcExecLogVO {

    @JsonLongId
    private Long id;
    private String traceId;
    private String chainName;
    private String chainVersion;
    private String compiledHash;
    private String traceStatus;
    private Long lastEventSequence;
    private String executeMode;
    private String requestId;
    private String operatorId;
    private String operatorName;
    private String requestJson;
    private String responseJson;
    private Integer success;
    private String errorMsg;
    private Long durationMs;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
    private Date startTime;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
    private Date endTime;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
    private Date createTime;
}
