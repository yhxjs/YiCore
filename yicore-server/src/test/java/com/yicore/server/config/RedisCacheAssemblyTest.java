/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.config;

import com.yicore.common.cache.CacheOps;
import com.yicore.common.cache.CacheOpsHolder;
import com.yicore.common.cache.MemoryCacheOps;
import com.yicore.common.cache.RedissonCacheOps;
import com.yicore.common.ws.NoOpWsHub;
import com.yicore.common.ws.WsHub;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 契约：redis 关闭 → MemoryCacheOps；bootstrap 注入 NoOpWsHub。
 * （不连真实 Redis；enabled=true 路径由 RedisConfiguration 在运行期装配。）
 */
class RedisCacheAssemblyTest {

    private CacheOps previous;

    @BeforeEach
    void snapshot() {
        previous = CacheOpsHolder.get();
    }

    @AfterEach
    void restore() {
        if (previous != null) {
            CacheOpsHolder.set(previous);
        } else {
            CacheOpsHolder.set(new MemoryCacheOps());
        }
    }

    @Test
    void whenRedisDisabled_bootstrapSetsMemoryCacheOps() {
        YicoreBootstrapConfig cfg = new YicoreBootstrapConfig();
        // 反射写入 redisEnabled=false（字段包可见性 private）
        setRedisEnabled(cfg, false);
        cfg.initCacheOps();

        assertInstanceOf(MemoryCacheOps.class, CacheOpsHolder.get());
    }

    @Test
    void whenRedisEnabled_bootstrapDoesNotOverwriteHolder() {
        RedissonCacheOps marker = new RedissonCacheOps(null);
        CacheOpsHolder.set(marker);

        YicoreBootstrapConfig cfg = new YicoreBootstrapConfig();
        setRedisEnabled(cfg, true);
        cfg.initCacheOps();

        // bootstrap 在 enabled=true 时不得改回 Memory
        assertTrue(CacheOpsHolder.get() == marker);
    }

    @Test
    void defaultWsHub_isNoOp() {
        YicoreBootstrapConfig cfg = new YicoreBootstrapConfig();
        WsHub hub = cfg.wsHub();
        assertNotNull(hub);
        assertInstanceOf(NoOpWsHub.class, hub);
    }

    private static void setRedisEnabled(YicoreBootstrapConfig cfg, boolean enabled) {
        try {
            var f = YicoreBootstrapConfig.class.getDeclaredField("redisEnabled");
            f.setAccessible(true);
            f.setBoolean(cfg, enabled);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
