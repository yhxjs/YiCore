/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain.dto;

import com.yicore.engine.web.JsonLongId;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
public class YcScriptValidateDTO {

    /** 主表 id；正式校验必须针对已持久化草稿。 */
    @NotNull(message = "id 不能为空")
    @JsonLongId
    private Long id;

    @NotNull(message = "versionNo 不能为空")
    private Integer versionNo;

    /** 客户端观察到的源码哈希，用于 CAS。 */
    @NotBlank(message = "sourceHash 不能为空")
    private String sourceHash;

}
