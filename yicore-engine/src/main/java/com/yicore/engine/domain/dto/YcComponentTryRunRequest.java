/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

@Data
public class YcComponentTryRunRequest {
    /** 引擎组件 id，白名单内 */
    @NotBlank(message = "componentId 不能为空")
    private String componentId;
    /** 节点配置，必须是 JSON 对象。 */
    private Object cmpData;
    /** 试跑输入，必须是 JSON 对象。 */
    private Object mockContext;
}
