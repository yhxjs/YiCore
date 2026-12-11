/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain.po;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;

@Data
@TableName("yc_ref_index")
public class YcRefIndex implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId
    private Long id;

    private String refType;

    private String refKey;

    private Long chainId;

    /** 链名冗余 */
    private String chainName;

    /** 草稿固定为 0，不可变版本使用真实版本号 */
    private Integer versionNo;

    /** DRAFT / VERSION */
    private String source;
}
