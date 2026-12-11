/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain.po;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.io.Serializable;
import java.util.Date;

@Data
@TableName("yc_exec_log")
public class YcExecLog implements Serializable {

    private static final long serialVersionUID = 1L;

    private Long tenantId;

    @TableId
    private Long id;

    private String traceId;

    private String chainName;

    private String chainVersion;

    private String compiledHash;

    private String traceStatus;

    private Long lastEventSequence;

    /** 执行模式 debug/biz/webhook */
    private String executeMode;

    private String environmentCode;

    private String requestId;

    private String idempotencyKey;

    /** 1异步 0同步 */
    private Integer asyncFlag;

    /** NONE/PENDING/SUCCESS/FAILED */
    private String callbackStatus;

    private Integer callbackAttempts;

    private String operatorId;

    private String operatorName;

    private String requestJson;

    private String responseJson;

    /** 1成功 0失败 NULL运行中/未结束 */
    private Integer success;

    private String errorMsg;

    private String errorStack;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
    private Date startTime;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
    private Date endTime;

    private Long durationMs;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
    private Date createTime;
}
