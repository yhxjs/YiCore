/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.Data;

import java.util.Map;
@Data
public class YcDebugRequest {
    @NotBlank(message = "chainName 不能为空")
    private String chainName;
    private Map<String, Object> params;

    /** 调试执行关联标识；不用于鉴权或幂等。 */
    @Pattern(regexp = "[0-9a-f]{32}", message = "traceId 须为 32 位小写十六进制字符串")
    private String traceId;
}
