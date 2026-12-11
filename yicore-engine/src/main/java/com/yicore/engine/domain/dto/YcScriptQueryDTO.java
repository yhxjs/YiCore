/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain.dto;

import com.yicore.common.web.PageQuery;
import lombok.Data;
import lombok.EqualsAndHashCode;

@EqualsAndHashCode(callSuper = true)
@Data
public class YcScriptQueryDTO extends PageQuery {

    /** 脚本 code（模糊） */
    private String scriptCode;

    /** 展示名（模糊） */
    private String scriptName;
    private String language;

    /** 1启用 0停用 */
    private Integer enable;

}
