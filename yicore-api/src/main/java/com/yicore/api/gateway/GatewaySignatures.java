/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.api.gateway;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;

/** 签名覆盖方向、凭证标识、时间、随机数和原始 HTTP body 摘要。 */
public final class GatewaySignatures {
    private GatewaySignatures() { }

    public static String sign(String secret, String direction, String key, String timestamp,
                              String nonce, byte[] body) {
        try {
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));
            String canonical = String.join("\n", GatewayProtocol.VERSION, direction, key, timestamp, nonce, digest);
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(Base64.getUrlDecoder().decode(secret), "HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) { throw new IllegalStateException("Gateway signature unavailable", e); }
    }

    public static boolean verify(String secret, String direction, String key, String timestamp,
                                 String nonce, byte[] body, String signature) {
        if (signature == null || signature.length() > 128 || timestamp == null || nonce == null) return false;
        try {
            long time = Long.parseLong(timestamp), now = System.currentTimeMillis();
            if (time < now - 300_000 || time > now + 300_000 || !nonce.matches("[A-Za-z0-9_-]{16,64}")) return false;
            return MessageDigest.isEqual(sign(secret, direction, key, timestamp, nonce, body).getBytes(StandardCharsets.US_ASCII),
                    signature.getBytes(StandardCharsets.US_ASCII));
        } catch (IllegalArgumentException e) { return false; }
    }
}
