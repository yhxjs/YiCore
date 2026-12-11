/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.config;

import com.yicore.engine.interaction.crypto.InteractionCryptoSuite;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.Data;

@Data
public class InteractionConsumerRequest {

    /** 修改时必须携带详情返回的版本。 */
    @Min(0)
    private Integer revision;

    @NotBlank(message = "consumerCode 不能为空")
    @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9._-]{1,63}", message = "consumerCode 格式非法")
    private String consumerCode;

    @NotBlank(message = "consumerName 不能为空")
    private String consumerName;

    @NotNull(message = "cryptoSuite 不能为空")
    private InteractionCryptoSuite cryptoSuite;

    @NotBlank(message = "callbackOrigin 不能为空")
    private String callbackOrigin;

    @NotBlank
    @Pattern(regexp = "development|test|production", message = "逻辑环境无效")
    private String environmentCode = "production";

    @NotBlank(message = "consumerPublicKey 不能为空")
    private String consumerPublicKey;

    @Min(value = 0, message = "enable 只能为 0 或 1")
    @Max(value = 1, message = "enable 只能为 0 或 1")
    private Integer enable = 1;
    @NotNull(message = "allowedChainCodes 必须明确提供")
    @jakarta.validation.constraints.Size(max = 200)
    private java.util.List<@NotBlank @jakarta.validation.constraints.Size(max = 128) String> allowedChainCodes;
}
