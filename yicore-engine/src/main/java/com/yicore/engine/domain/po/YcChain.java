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
@TableName("yc_chain")
public class YcChain implements Serializable {

    private static final long serialVersionUID = 1L;

    private Long tenantId;

    @TableId
    private Long id;

    private String chainName;

    private String chainDesc;

    private String irJson;

    private String irSchemaVersion;

    private String compiledHash;


    private Long registryRevision;

    /** 1启用 0停用 */
    private Integer enable;

    /** 乐观锁版本 */
    private Integer version;

    private Integer draftVersionNo;

    /** 已发布版本号，null=从未发布 */
    private Integer publishedVersionNo;

    private String publishStatus;

    private String createBy;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
    private Date createTime;

    private String updateBy;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
    private Date updateTime;

    /** 删除标志（0正常 2删除） */
    private String delFlag;
}
