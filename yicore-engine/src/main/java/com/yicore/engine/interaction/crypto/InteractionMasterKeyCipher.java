/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.crypto;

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

public final class InteractionMasterKeyCipher {

    private static final int MASTER_KEY_BYTES = 32;
    private static final int IV_BYTES = 12;
    private static final int TAG_BYTES = 16;
    /** AAD 隔离私钥密文与其他加密用途。 */
    private static final String VERSION = "v2";
    private static final byte[] AAD = "yc-interaction.v2".getBytes(StandardCharsets.US_ASCII);

    private final SecureRandom secureRandom = new SecureRandom();
    private final byte[] masterKey;
    private final String unavailableReason;

    public InteractionMasterKeyCipher(String encodedMasterKey) {
        byte[] decoded = null;
        String reason = null;
        if (encodedMasterKey == null || encodedMasterKey.isBlank()) {
            reason = "YICORE_INTERACTION_MASTER_KEY 未配置";
        } else {
            try {
                decoded = Base64.getDecoder().decode(encodedMasterKey.trim());
                if (decoded.length != MASTER_KEY_BYTES) {
                    reason = "YICORE_INTERACTION_MASTER_KEY 解码后必须为 32 字节";
                    decoded = null;
                }
            } catch (IllegalArgumentException exception) {
                reason = "YICORE_INTERACTION_MASTER_KEY 必须是 Base64 编码的 32 字节密钥";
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

    public String encrypt(byte[] plaintext) {
        requireConfigured();
        if (plaintext == null || plaintext.length == 0) {
            throw new InteractionCryptoException("私钥不能为空");
        }
        byte[] iv = randomBytes(IV_BYTES);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(masterKey, "AES"),
                    new GCMParameterSpec(TAG_BYTES * Byte.SIZE, iv));
            cipher.updateAAD(AAD);
            byte[] encrypted = cipher.doFinal(plaintext);
            byte[] ciphertext = Arrays.copyOf(encrypted, encrypted.length - TAG_BYTES);
            byte[] tag = Arrays.copyOfRange(encrypted, encrypted.length - TAG_BYTES, encrypted.length);
            Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
            return String.join(".", VERSION,
                    encoder.encodeToString(iv),
                    encoder.encodeToString(ciphertext),
                    encoder.encodeToString(tag));
        } catch (GeneralSecurityException exception) {
            throw new InteractionCryptoException("私钥加密失败", exception);
        }
    }

    public byte[] decrypt(String stored) {
        requireConfigured();
        if (stored == null) {
            throw new InteractionCryptoException("私钥密文不能为空");
        }
        String[] parts = stored.split("\\.", -1);
        if (parts.length != 4 || !VERSION.equals(parts[0])) {
            throw new InteractionCryptoException("私钥密文格式无效");
        }
        try {
            Base64.Decoder decoder = Base64.getUrlDecoder();
            byte[] iv = decoder.decode(parts[1]);
            byte[] ciphertext = decoder.decode(parts[2]);
            byte[] tag = decoder.decode(parts[3]);
            if (iv.length != IV_BYTES || tag.length != TAG_BYTES) {
                throw new InteractionCryptoException("私钥密文格式无效");
            }
            byte[] encrypted = new byte[ciphertext.length + tag.length];
            System.arraycopy(ciphertext, 0, encrypted, 0, ciphertext.length);
            System.arraycopy(tag, 0, encrypted, ciphertext.length, tag.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(masterKey, "AES"),
                    new GCMParameterSpec(TAG_BYTES * Byte.SIZE, iv));
            cipher.updateAAD(AAD);
            return cipher.doFinal(encrypted);
        } catch (InteractionCryptoException exception) {
            throw exception;
        } catch (GeneralSecurityException | IllegalArgumentException exception) {
            throw new InteractionCryptoException("私钥密文认证失败", exception);
        }
    }

    private void requireConfigured() {
        if (!isConfigured()) {
            throw new EnginePlatformException(
                    EngineErrorCode.REGISTRY_UNAVAILABLE,
                    unavailableReason);
        }
    }

    private byte[] randomBytes(int length) {
        byte[] bytes = new byte[length];
        secureRandom.nextBytes(bytes);
        return bytes;
    }
}
