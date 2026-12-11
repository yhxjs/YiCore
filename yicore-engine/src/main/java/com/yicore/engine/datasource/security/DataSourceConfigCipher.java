/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.datasource.security;

import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

public final class DataSourceConfigCipher {

    private static final int MASTER_KEY_BYTES = 32;
    private static final int IV_BYTES = 12;
    private static final int TAG_BYTES = 16;
    private static final String PRODUCT = "yc-ds";
    private static final String VERSION = "v1";
    private static final byte[] AAD = (PRODUCT + "." + VERSION)
            .getBytes(StandardCharsets.US_ASCII);

    private final SecureRandom secureRandom = new SecureRandom();
    private final byte[] masterKey;
    private final String unavailableReason;

    public DataSourceConfigCipher(String encodedMasterKey) {
        byte[] decoded = null;
        String reason = null;
        if (encodedMasterKey == null || encodedMasterKey.isBlank()) {
            reason = "YICORE_DATASOURCE_MASTER_KEY 未配置";
        } else {
            try {
                decoded = Base64.getDecoder().decode(encodedMasterKey.trim());
                if (decoded.length != MASTER_KEY_BYTES) {
                    decoded = null;
                    reason = "YICORE_DATASOURCE_MASTER_KEY 解码后必须为 32 字节";
                }
            } catch (IllegalArgumentException exception) {
                reason = "YICORE_DATASOURCE_MASTER_KEY 必须是 Base64 编码的 32 字节密钥";
            }
        }
        this.masterKey = decoded;
        this.unavailableReason = reason;
    }

    public boolean isConfigured() {
        return masterKey != null;
    }

    public String unavailableReason() {
        return unavailableReason;
    }

    public String encrypt(String plaintext) {
        requireConfigured();
        if (plaintext == null || plaintext.isBlank()) {
            throw invalidRequest("数据源配置不能为空");
        }
        byte[] iv = new byte[IV_BYTES];
        secureRandom.nextBytes(iv);
        try {
            Cipher cipher = cipher(Cipher.ENCRYPT_MODE, iv);
            byte[] encrypted = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] ciphertext = Arrays.copyOf(encrypted, encrypted.length - TAG_BYTES);
            byte[] tag = Arrays.copyOfRange(encrypted, encrypted.length - TAG_BYTES, encrypted.length);
            Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
            return String.join(".", PRODUCT, VERSION,
                    encoder.encodeToString(iv),
                    encoder.encodeToString(ciphertext),
                    encoder.encodeToString(tag));
        } catch (GeneralSecurityException exception) {
            throw persistenceFailure("数据源配置加密失败", exception);
        }
    }

    public String decrypt(String stored) {
        requireConfigured();
        if (stored == null) {
            throw persistenceFailure("数据源配置密文不能为空", null);
        }
        String[] parts = stored.split("\\.", -1);
        if (parts.length != 5 || !PRODUCT.equals(parts[0]) || !VERSION.equals(parts[1])) {
            throw persistenceFailure("数据源配置密文格式无效", null);
        }
        try {
            Base64.Decoder decoder = Base64.getUrlDecoder();
            byte[] iv = decoder.decode(parts[2]);
            byte[] ciphertext = decoder.decode(parts[3]);
            byte[] tag = decoder.decode(parts[4]);
            if (iv.length != IV_BYTES || tag.length != TAG_BYTES || ciphertext.length == 0) {
                throw persistenceFailure("数据源配置密文格式无效", null);
            }
            byte[] encrypted = new byte[ciphertext.length + tag.length];
            System.arraycopy(ciphertext, 0, encrypted, 0, ciphertext.length);
            System.arraycopy(tag, 0, encrypted, ciphertext.length, tag.length);
            Cipher cipher = cipher(Cipher.DECRYPT_MODE, iv);
            return new String(cipher.doFinal(encrypted), StandardCharsets.UTF_8);
        } catch (EnginePlatformException exception) {
            throw exception;
        } catch (GeneralSecurityException | IllegalArgumentException exception) {
            throw persistenceFailure("数据源配置密文认证失败", exception);
        }
    }

    private Cipher cipher(int mode, byte[] iv) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, new SecretKeySpec(masterKey, "AES"),
                new GCMParameterSpec(TAG_BYTES * Byte.SIZE, iv));
        cipher.updateAAD(AAD);
        return cipher;
    }

    private void requireConfigured() {
        if (!isConfigured()) {
            throw new EnginePlatformException(EngineErrorCode.REGISTRY_UNAVAILABLE, unavailableReason);
        }
    }

    private static EnginePlatformException invalidRequest(String message) {
        return new EnginePlatformException(EngineErrorCode.INVALID_REQUEST, message);
    }

    private static EnginePlatformException persistenceFailure(String message, Throwable cause) {
        return cause == null
                ? new EnginePlatformException(EngineErrorCode.PERSISTENCE_FAILED, message)
                : new EnginePlatformException(EngineErrorCode.PERSISTENCE_FAILED, message, cause);
    }
}
