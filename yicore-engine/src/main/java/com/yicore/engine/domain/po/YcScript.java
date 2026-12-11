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
@TableName("yc_script")
public class YcScript implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId
    private Long id;

    private String scriptCode;
    private String scriptName;

    /** 脚本语言（groovy/js等） */
    private String language;
    private String scriptData;

    private String sourceHash;

    private Integer draftVersionNo;

    private Integer publishedVersionNo;

    private String publishStatus;

    private Long registryRevision;

    /** 1启用 0停用 */
    private Integer enable;

    /** 乐观锁版本 */
    private Integer version;

    private String createBy;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
    private Date createTime;

    private String updateBy;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
    private Date updateTime;

    /** 删除标志（0正常 2删除） */
    private String delFlag;
}
