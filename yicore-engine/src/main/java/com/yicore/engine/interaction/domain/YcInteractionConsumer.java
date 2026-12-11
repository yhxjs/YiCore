/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.domain;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.util.Date;

@Data
@TableName("yc_interaction_consumer")
public class YcInteractionConsumer {

    @TableId
    private Long id;
    private Long tenantId;
    private Integer revision;
    private String consumerCode;
    private String consumerName;
    private String cryptoSuite;
    private String callbackOrigin;
    private String environmentCode;
    private String consumerPublicKey;
    private String consumerKeyFingerprint;
    private Integer enable;
    private String createBy;
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
    private Date createTime;
    private String updateBy;
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
    private Date updateTime;
    private String delFlag;
}
