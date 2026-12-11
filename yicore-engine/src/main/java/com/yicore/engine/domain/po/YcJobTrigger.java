/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain.po;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.io.Serializable;
import java.util.Date;

@Data
@TableName("yc_job_trigger")
public class YcJobTrigger implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;

    private String jobKey;

    private Long chainId;

    private String chainCode;

    private String cron;

    private String zoneId;

    private String paramsJson;
    private Long executionUserId;

    private String environmentCode;

    /** 1 暂停 0 运行 */
    private Integer paused;

    /** local | xxl | none */
    private String provider;

    /** 反向同步后的 XXL 任务 ID */
    private Long xxlJobId;

    /** NONE | PENDING | SYNCING | SYNCED | FAILED */
    private String syncStatus;

    private String syncMsg;

    /** 0 正常 1 删除 */
    private Integer delFlag;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
    private Date createTime;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
    private Date updateTime;
}
