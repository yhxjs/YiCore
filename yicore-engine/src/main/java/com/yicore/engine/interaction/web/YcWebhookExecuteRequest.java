/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.web;

import com.yicore.engine.execute.WebhookIdempotencyKey;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.Map;

@Data
public class YcWebhookExecuteRequest {

    @NotBlank(message = "chainName 不能为空")
    private String chainName;

    private Map<String, Object> params;

    private Boolean async;

    private String callbackPath;

    @Size(max = WebhookIdempotencyKey.MAX_RAW_LENGTH,
            message = "idempotencyKey 长度不能超过 128")
    @Pattern(regexp = WebhookIdempotencyKey.RAW_PATTERN,
            message = "idempotencyKey 格式非法")
    private String idempotencyKey;
}
