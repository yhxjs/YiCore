/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain.po;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.Instant;

@Data
@TableName("yc_execution_job")
public class YcExecutionJob implements Serializable {

    private static final long serialVersionUID = 1L;

    private Long tenantId;

    @TableId(value = "exec_id", type = IdType.INPUT)
    private Long execId;
    private String traceId;
    private String consumerCode;
    private String chainName;
    private String environmentCode;
    private String dedupKey;
    private String payloadCiphertext;
    private String resultCiphertext;
    private String status;
    private Integer attemptCount;
    private Integer maxAttempts;
    private Instant nextAttemptAt;
    private String leaseOwner;
    private Instant leaseUntil;
    private String failureStage;
    private String lastErrorCode;
    private String lastErrorMessage;
    private Instant deadLetteredAt;
    private Instant startedAt;
    private Instant completedAt;
    private Instant createTime;
    private Instant updateTime;
}
