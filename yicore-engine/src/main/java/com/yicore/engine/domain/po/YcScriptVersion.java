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
@TableName("yc_script_version")
public class YcScriptVersion implements Serializable {
    private static final long serialVersionUID = 1L;

    @TableId
    private Long id;
    private Long scriptId;
    private Integer versionNo;
    private String action;
    private String language;
    private String source;
    private String sourceHash;
    private String validateReportJson;
    private String remark;
    private String createBy;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
    private Date createTime;
}
