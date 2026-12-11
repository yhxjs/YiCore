/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain.vo;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.yicore.engine.web.JsonLongId;
import lombok.Data;

import java.util.Date;

@Data
public class YcScriptVO {

    private java.util.Set<String> permissions = java.util.Set.of();

    @JsonLongId
    private Long id;

    private String scriptCode;

    private String scriptName;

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
}
