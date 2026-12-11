/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.crypto;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;

public final class InteractionPemCodec {

    private static final Base64.Encoder MIME_ENCODER = Base64.getMimeEncoder(64, new byte[]{'\n'});

    private InteractionPemCodec() {
    }

    public static byte[] decode(String value) {
        if (value == null || value.isBlank()) {
            throw new InteractionCryptoException("密钥不能为空");
        }
        String normalized = value.trim()
                .replaceAll("-----BEGIN [^-]+-----", "")
                .replaceAll("-----END [^-]+-----", "")
                .replaceAll("\\s", "");
        try {
            return Base64.getDecoder().decode(normalized);
        } catch (IllegalArgumentException exception) {
            throw new InteractionCryptoException("密钥不是合法的 PEM 或 Base64 DER", exception);
        }
    }

    public static String publicKeyPem(byte[] der) {
        return pem("PUBLIC KEY", der);
    }

    public static String privateKeyPem(byte[] der) {
        return pem("PRIVATE KEY", der);
    }

    public static String fingerprint(byte[] der) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(der));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }

    private static String pem(String label, byte[] der) {
        if (der == null || der.length == 0) {
            throw new InteractionCryptoException("密钥不能为空");
        }
        String body = MIME_ENCODER.encodeToString(der);
        return "-----BEGIN " + label + "-----\n"
                + body + "\n-----END " + label + "-----\n";
    }
}
