/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.common.job;

import java.util.Locale;

/** Supported scheduler implementations persisted by job triggers. */
public enum JobProvider {
    NONE("none"),
    LOCAL("local"),
    XXL("xxl");

    private final String id;

    JobProvider(String id) {
        this.id = id;
    }

    /**
     * 返回写入持久化记录的稳定 provider 标识。
     *
     * @return 小写 provider 标识
     */
    public String id() {
        return id;
    }

    /**
     * 解析持久化或配置中的 provider 标识。
     *
     * @param value provider 名称或标识
     * @return 对应的 provider
     * @throws IllegalArgumentException 当值为空或不受支持时抛出
     */
    public static JobProvider parse(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("job provider is required");
        }
        try {
            return valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException unsupported) {
            throw new IllegalArgumentException("unsupported job provider: " + value, unsupported);
        }
    }
}
