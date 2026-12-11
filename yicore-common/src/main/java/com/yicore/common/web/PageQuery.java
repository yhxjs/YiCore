/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.common.web;

import lombok.Data;

@Data
public class PageQuery {

    private static final int DEFAULT_CURRENT = 1;
    private static final int DEFAULT_SIZE = 10;
    private static final int MAX_SIZE = 100;

    /** 当前页码（从1开始） */
    private Integer current = 1;
    private Integer size = 10;

    public Integer getOffset() {
        int safeCurrent = PageQuery.normalizeCurrent(current);
        int safeSize = PageQuery.normalizeSize(size);
        return (safeCurrent - 1) * safeSize;
    }

    public static int normalizeCurrent(Integer current) {
        return Math.max(1, current != null ? current : DEFAULT_CURRENT);
    }

    public static int normalizeSize(Integer size) {
        return Math.min(MAX_SIZE, Math.max(1, size != null ? size : DEFAULT_SIZE));
    }
}
