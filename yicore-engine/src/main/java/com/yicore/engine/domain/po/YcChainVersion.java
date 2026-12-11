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
@TableName("yc_chain_version")
public class YcChainVersion implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId
    private Long id;

    private Long chainId;

    private Integer versionNo;

    /** SAVE_DRAFT / PUBLISH / ROLLBACK / IMPORT */
    private String action;

    private String irJson;

    private String irSchemaVersion;

    private String compiledHash;

    /** 静态校验报告 JSON；仅 STATIC_VALIDATE_* 有值 */
    private String validateReportJson;

    private String remark;

    private String createBy;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
    private Date createTime;
}
