/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain.dto;

import com.yicore.engine.web.JsonLongId;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;
@Data
public class YcScriptDTO {

    /** 主键（修改时必填） */
    @JsonLongId
    private Long id;

    /** 全局唯一脚本标识 */
    @NotBlank(message = "scriptCode 不能为空")
    @Size(max = 128, message = "scriptCode 长度不能超过128")
    private String scriptCode;
    @Size(max = 255, message = "scriptName 长度不能超过255")
    private String scriptName;

    /** 脚本语言（groovy/js） */
    @NotBlank(message = "language 不能为空")
    @Size(max = 32, message = "language 长度不能超过32")
    private String language;
    @NotBlank(message = "scriptData 不能为空")
    private String scriptData;

    /** 1启用 0停用 */
    private Integer enable;

    /** 乐观锁版本（修改时必填） */
    private Integer version;
}
