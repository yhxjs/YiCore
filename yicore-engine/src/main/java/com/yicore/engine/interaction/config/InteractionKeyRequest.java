/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.config;

import com.yicore.engine.interaction.crypto.InteractionCryptoSuite;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
public class InteractionKeyRequest {

    @NotNull(message = "scopeType 不能为空")
    private InteractionScopeType scopeType;
    private String scopeRef;
    @NotNull(message = "cryptoSuite 不能为空")
    private InteractionCryptoSuite cryptoSuite;
    private String publicKeyPem;
    private String privateKeyPem;
    private String expectedKeyVersion;
}
