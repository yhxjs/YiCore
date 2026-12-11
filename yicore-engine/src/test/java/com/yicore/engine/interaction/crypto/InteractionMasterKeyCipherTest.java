/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.crypto;

import com.yicore.engine.exception.EnginePlatformException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InteractionMasterKeyCipherTest {

    @Test
    void encryptsPrivateKeyWithoutPersistingPlaintext() {
        InteractionMasterKeyCipher cipher = configuredCipher();
        byte[] privateKey = "sensitive-private-key".getBytes(StandardCharsets.UTF_8);

        String stored = cipher.encrypt(privateKey);

        assertThat(stored).startsWith("v2.");
        assertThat(stored.split("\\.")).hasSize(4);
        assertThat(stored).doesNotContain("sensitive-private-key");
        assertThat(stored).doesNotContain(Base64.getEncoder().encodeToString(privateKey));
        assertThat(cipher.decrypt(stored)).isEqualTo(privateKey);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3})
    void rejectsTamperedEnvelope(int part) {
        InteractionMasterKeyCipher cipher = configuredCipher();
        String[] parts = cipher.encrypt("private-key".getBytes(StandardCharsets.UTF_8)).split("\\.", -1);
        byte[] bytes = Base64.getUrlDecoder().decode(parts[part]);
        bytes[0] ^= 1;
        parts[part] = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);

        assertThatThrownBy(() -> cipher.decrypt(String.join(".", parts)))
                .isInstanceOf(InteractionCryptoException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"v1.a.b.c", "v9.a.b.c", "not-an-envelope"})
    void rejectsUnsupportedEnvelope(String stored) {
        assertThatThrownBy(() -> configuredCipher().decrypt(stored))
                .isInstanceOf(InteractionCryptoException.class)
                .hasMessageContaining("格式无效");
    }

    @Test
    void missingOrInvalidMasterKeyKeepsInteractionOperationsUnavailable() {
        InteractionMasterKeyCipher missing = new InteractionMasterKeyCipher("");
        InteractionMasterKeyCipher invalid = new InteractionMasterKeyCipher(
                Base64.getEncoder().encodeToString(new byte[16]));

        assertThat(missing.isConfigured()).isFalse();
        assertThat(invalid.isConfigured()).isFalse();
        assertThatThrownBy(() -> missing.encrypt(new byte[]{1}))
                .isInstanceOf(EnginePlatformException.class)
                .hasMessageContaining("YICORE_INTERACTION_MASTER_KEY");
        assertThatThrownBy(() -> invalid.encrypt(new byte[]{1}))
                .isInstanceOf(EnginePlatformException.class)
                .hasMessageContaining("32");
    }

    private static byte[] randomMasterKey() {
        byte[] masterKey = new byte[32];
        new SecureRandom().nextBytes(masterKey);
        return masterKey;
    }

    private static InteractionMasterKeyCipher configuredCipher() {
        return new InteractionMasterKeyCipher(
                Base64.getEncoder().encodeToString(randomMasterKey()));
    }
}
