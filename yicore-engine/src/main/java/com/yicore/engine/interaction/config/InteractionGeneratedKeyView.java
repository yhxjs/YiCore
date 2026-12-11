/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.config;

import com.yicore.engine.interaction.crypto.InteractionCryptoSuite;
import lombok.Data;

@Data
public class InteractionGeneratedKeyView {

    private InteractionScopeType scopeType;
    private String scopeRef;
    private InteractionCryptoSuite cryptoSuite;
    private String publicKeyPem;
    private String privateKeyPem;
    private String keyFingerprint;
    private String keyVersion;
}
