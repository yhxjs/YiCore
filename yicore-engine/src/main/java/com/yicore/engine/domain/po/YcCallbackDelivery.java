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
@TableName("yc_callback_delivery")
public class YcCallbackDelivery implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(value = "delivery_id", type = IdType.INPUT)
    private Long deliveryId;
    private Long execId;
    private String traceId;
    private String source;
    private String eventType;
    private String consumerCode;
    private String callbackPath;
    private String deliveryKey;
    private String payloadCiphertext;
    private String status;
    private Integer attemptCount;
    private Integer maxAttempts;
    private Instant nextAttemptAt;
    private String leaseOwner;
    private Instant leaseUntil;
    private Integer lastHttpStatus;
    private String lastErrorCode;
    private String lastErrorMessage;
    private Instant firstAttemptAt;
    private Instant completedAt;
    private Instant deadLetteredAt;
    private Instant createTime;
    private Instant updateTime;
}
