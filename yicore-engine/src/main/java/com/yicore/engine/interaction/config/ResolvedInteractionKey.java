/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.config;

import com.yicore.engine.interaction.crypto.InteractionCryptoSuite;

public record ResolvedInteractionKey(
        InteractionScopeType scopeType,
        String scopeRef,
        InteractionCryptoSuite cryptoSuite,
        byte[] publicKey,
        byte[] privateKey,
        String fingerprint) {

    public ResolvedInteractionKey {
        publicKey = publicKey.clone();
        privateKey = privateKey.clone();
    }

    @Override
    public byte[] publicKey() {
        return publicKey.clone();
    }

    @Override
    public byte[] privateKey() {
        return privateKey.clone();
    }
}
