/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute;

import org.apache.commons.lang3.StringUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Pattern;

/** Normalizes external webhook keys into the single internal storage representation. */
public final class WebhookIdempotencyKey {

    public static final int MAX_RAW_LENGTH = 128;
    public static final String RAW_PATTERN =
            "[A-Za-z0-9][A-Za-z0-9._:-]{0,127}";

    private static final String NAMESPACE = "webhook\n";
    private static final int REFERENCE_LENGTH = 12;
    private static final Pattern STORAGE_KEY_PATTERN = Pattern.compile("[0-9a-f]{64}");

    private WebhookIdempotencyKey() {
    }

    public static String normalizeRaw(String rawKey) {
        return StringUtils.trimToNull(rawKey);
    }

    public static String storageKey(long tenantId, String consumerCode, String rawKey) {
        String normalizedKey = normalizeRaw(rawKey);
        if (normalizedKey == null) {
            return null;
        }
        String normalizedConsumer = StringUtils.trimToNull(consumerCode);
        if (normalizedConsumer == null) {
            throw new IllegalArgumentException("consumerCode cannot be blank");
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] material = (NAMESPACE + tenantId + "\n" + normalizedConsumer + "\n" + normalizedKey)
                    .getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(digest.digest(material));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    public static String reference(String storageKey) {
        if (storageKey == null || !STORAGE_KEY_PATTERN.matcher(storageKey).matches()) {
            return "invalid";
        }
        return storageKey.substring(0, REFERENCE_LENGTH);
    }
}
