/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain.po;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.io.Serializable;
import java.util.Date;

@Data
@TableName("yc_exec_step")
public class YcExecStep implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId
    private Long id;

    private Long execId;

    private String traceId;

    private Integer stepOrder;

    private String nodeId;

    /** 指标聚合用节点 key（非表字段） */
    @TableField(exist = false)
    private String nodeKey;

    private String nodeName;
    private String nodeType;

    private String eventType;

    private Integer attempt;

    private String chainCode;

    private String chainVersion;

    private String detailJson;

    /** 1成功 0失败 */
    private Integer success;

    private String errorMsg;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
    private Date startTime;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
    private Date endTime;

    private Long durationMs;

    private String contextSnapshot;
}
