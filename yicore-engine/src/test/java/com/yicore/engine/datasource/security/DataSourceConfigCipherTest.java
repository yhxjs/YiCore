/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.datasource.security;

import com.yicore.engine.exception.EnginePlatformException;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DataSourceConfigCipherTest {

    @Test
    void encryptsWithRandomVersionedEnvelopesAndRoundTrips() {
        DataSourceConfigCipher cipher = configuredCipher();
        String plaintext = "{\"url\":\"https://example.test\"}";

        String first = cipher.encrypt(plaintext);
        String second = cipher.encrypt(plaintext);

        assertThat(first).startsWith("yc-ds.v1.").isNotEqualTo(second);
        assertThat(cipher.decrypt(first)).isEqualTo(plaintext);
        assertThat(cipher.decrypt(second)).isEqualTo(plaintext);
    }

    @Test
    void rejectsPlaintextUnknownVersionsAndTamperedCiphertext() {
        DataSourceConfigCipher cipher = configuredCipher();
        String encrypted = cipher.encrypt("{\"headers\":{}}");
        String[] parts = encrypted.split("\\.");
        char replacement = parts[3].charAt(0) == 'A' ? 'B' : 'A';
        parts[3] = replacement + parts[3].substring(1);
        String tampered = String.join(".", parts);

        assertThatThrownBy(() -> cipher.decrypt("{\"headers\":{}}"))
                .isInstanceOf(EnginePlatformException.class);
        assertThatThrownBy(() -> cipher.decrypt(encrypted.replace("yc-ds.v1.", "yc-ds.v2.")))
                .isInstanceOf(EnginePlatformException.class);
        assertThatThrownBy(() -> cipher.decrypt(tampered))
                .isInstanceOf(EnginePlatformException.class);
    }

    @Test
    void keepsApplicationAvailableButFailsCryptographicOperationsWithoutAValidKey() {
        DataSourceConfigCipher missing = new DataSourceConfigCipher("");
        DataSourceConfigCipher malformed = new DataSourceConfigCipher("not-base64");
        DataSourceConfigCipher wrongLength = new DataSourceConfigCipher(
                Base64.getEncoder().encodeToString(new byte[16]));

        assertThat(missing.isConfigured()).isFalse();
        assertThat(malformed.isConfigured()).isFalse();
        assertThat(wrongLength.isConfigured()).isFalse();
        assertThatThrownBy(() -> missing.encrypt("{}"))
                .isInstanceOf(EnginePlatformException.class);
        assertThatThrownBy(() -> malformed.decrypt("yc-ds.v1.a.b.c"))
                .isInstanceOf(EnginePlatformException.class);
    }

    private static DataSourceConfigCipher configuredCipher() {
        byte[] key = "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.US_ASCII);
        return new DataSourceConfigCipher(Base64.getEncoder().encodeToString(key));
    }
}
