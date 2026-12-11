/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.util;

/**
 * LIKE 关键词通配符转义。
 * <p>
 * 用户输入关键词直传 {@code LIKE CONCAT('%', #{kw}, '%')} 时，{@code %}、{@code _}
 * 会被当作通配符（可注入全表匹配模式）。MySQL 默认转义符为反斜杠，
 * 须先转义反斜杠本身，再转义 {@code %} 与 {@code _}。
 * </p>
 */
public final class LikeKeywordEscapeUtil {

    private LikeKeywordEscapeUtil() {
    }

    /**
     * 转义 LIKE 通配符，使关键词按字面量匹配。
     *
     * @param keyword 原始关键词，可为 null
     * @return 转义后的关键词；入参为 null 时返回 null
     */
    public static String escape(String keyword) {
        if (keyword == null) {
            return null;
        }
        return keyword
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }
}
