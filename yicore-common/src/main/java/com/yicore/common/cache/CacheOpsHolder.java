/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.common.cache;

/** 提供启动时选定的缓存实现。 */
public final class CacheOpsHolder {

    private static volatile CacheOps INSTANCE = new MemoryCacheOps();

    private CacheOpsHolder() {
    }

    public static void set(CacheOps ops) {
        if (ops == null) {
            throw new IllegalArgumentException("CacheOps must not be null");
        }
        INSTANCE = ops;
    }

    /** Redis 关闭时切回内存，已有内存实例的订阅状态保持不变。 */
    public static void resetToMemory() {
        if (INSTANCE instanceof MemoryCacheOps) {
            return;
        }
        INSTANCE = new MemoryCacheOps();
    }

    public static CacheOps get() {
        return INSTANCE;
    }
}
