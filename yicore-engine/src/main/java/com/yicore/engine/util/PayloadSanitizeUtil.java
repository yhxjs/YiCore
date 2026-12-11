/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.util;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.trace.TraceDetailSanitizer;

import java.nio.charset.StandardCharsets;

/**
 * Payload 脱敏与截断工具。
 * <p>
 * 对 JSON/文本中的敏感字段值做掩码，并按字节上限截断。
 * </p>
 */
public final class PayloadSanitizeUtil {

    private static final String TRUNCATE_MARK = "...(truncated)";

    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final TraceDetailSanitizer SANITIZER =
            new TraceDetailSanitizer(JSON, 8, Integer.MAX_VALUE);

    private PayloadSanitizeUtil() {
    }

    /**
     * 脱敏敏感字段并按最大字节数截断。
     *
     * @param jsonOrText 原始 JSON 或文本，可为 null
     * @param maxBytes   最大字节数（UTF-8）；小于等于 0 时仅脱敏不截断
     * @return 脱敏（并可能截断）后的字符串
     */
    public static String sanitizeAndTruncate(String jsonOrText, int maxBytes) {
        if (jsonOrText == null) {
            return null;
        }
        String sanitized = maskSensitive(jsonOrText);
        if (maxBytes <= 0) {
            return sanitized;
        }
        return truncateByBytes(sanitized, maxBytes);
    }

    private static String maskSensitive(String text) {
        try {
            // 先解析键名及嵌套值，统一复用轨迹脱敏策略，避免转义键或非字符串值绕过。
            return SANITIZER.sanitize(JSON.readValue(text, Object.class));
        } catch (JsonProcessingException notJson) {
            return SANITIZER.sanitizeText(text, Integer.MAX_VALUE);
        }
    }

    private static String truncateByBytes(String text, int maxBytes) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= maxBytes) {
            return text;
        }
        // 预留截断标记字节，尽量保证总长度接近 maxBytes
        byte[] markBytes = TRUNCATE_MARK.getBytes(StandardCharsets.UTF_8);
        if (maxBytes <= markBytes.length) {
            return TRUNCATE_MARK.substring(0, maxBytes);
        }
        int keep = Math.max(0, maxBytes - markBytes.length);
        // 避免截断在 UTF-8 多字节字符中间
        while (keep > 0 && (bytes[keep] & 0xC0) == 0x80) {
            keep--;
        }
        String head = new String(bytes, 0, keep, StandardCharsets.UTF_8);
        return head + TRUNCATE_MARK;
    }
}
