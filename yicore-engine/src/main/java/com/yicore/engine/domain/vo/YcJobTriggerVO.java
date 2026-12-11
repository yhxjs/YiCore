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
public class YcJobTriggerVO {

    @JsonLongId
    private Long id;
    private String jobKey;
    @JsonLongId
    private Long chainId;
    private String chainCode;
    private String cron;
    private String zoneId;
    private String paramsJson;
    @JsonLongId
    private Long executionUserId;
    private String environmentCode;
    private Integer paused;
    private String provider;
    @JsonLongId
    private Long xxlJobId;
    private String syncStatus;
    private String syncMsg;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
    private Date createTime;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
    private Date updateTime;
}
