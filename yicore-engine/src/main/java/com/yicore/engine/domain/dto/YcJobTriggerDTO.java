/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain.dto;

import com.yicore.engine.web.JsonLongId;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class YcJobTriggerDTO {

    @JsonLongId
    private Long id;

    @NotBlank(message = "jobKey 不能为空")
    @Size(max = 64, message = "jobKey 长度不能超过64")
    private String jobKey;

    @JsonLongId
    @NotNull(message = "chainId 不能为空")
    @Positive(message = "chainId 必须为正整数")
    private Long chainId;

    @NotBlank(message = "cron 不能为空")
    @Size(max = 64, message = "cron 长度不能超过64")
    private String cron;

    @Size(max = 64, message = "zoneId 长度不能超过64")
    private String zoneId;

    private String paramsJson;

    @NotBlank
    @jakarta.validation.constraints.Pattern(regexp = "development|test|production", message = "逻辑环境无效")
    private String environmentCode = "production";

    /** true 暂停 / false 运行；null 时默认 false */
    private Boolean paused;

    /** local | xxl | none；null/空白时使用当前配置的调度 provider，显式值必须与其一致 */
    @Size(max = 16, message = "provider 长度不能超过16")
    private String provider;
}
