/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.config;

import com.yicore.engine.interaction.crypto.InteractionCryptoSuite;
import lombok.Data;

import java.util.Date;

@Data
public class InteractionKeyStatusView {

    private InteractionScopeType scopeType;
    private String scopeRef;
    private InteractionCryptoSuite cryptoSuite;
    private boolean configured;
    private boolean masterKeyConfigured;
    private String publicKeyPem;
    private String keyFingerprint;
    private String keyVersion;
    private Date updateTime;
}
