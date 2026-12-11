/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.config;

import com.yicore.common.cache.CacheOpsHolder;
import jakarta.annotation.PreDestroy;
import com.yicore.common.cache.RedissonCacheOps;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Redis / Redisson 真装配：仅当 {@code yicore.redis.enabled=true} 生效。
 * <p>
 * - 创建 {@link RedissonClient}（单机 {@code yicore.redis.address}）
 * - {@link CacheOpsHolder#set} → {@link RedissonCacheOps}
 * <p>
 * {@code enabled=false} 时本配置不加载；由 {@link YicoreBootstrapConfig} 保持
 * {@link com.yicore.common.cache.MemoryCacheOps}。
 * <p>
 * {@link com.yicore.common.ws.WsHub} 默认仍为 {@link com.yicore.common.ws.NoOpWsHub}
 * （实时推送可 NoOp，UI 可轮询/刷新）。
 */
@Configuration
@ConditionalOnProperty(prefix = "yicore.redis", name = "enabled", havingValue = "true")
public class RedisConfiguration {

    private static final Logger log = LoggerFactory.getLogger(RedisConfiguration.class);

    @Value("${yicore.redis.address:redis://127.0.0.1:6379}")
    private String address;

    @Value("${yicore.redis.password:}")
    private String password;

    @Bean(destroyMethod = "shutdown")
    public RedissonClient redissonClient() {
        Config config = new Config();
        org.redisson.config.SingleServerConfig server =
                config.useSingleServer().setAddress(address);
        if (password != null && !password.isBlank()) {
            server.setPassword(password);
        }
        RedissonClient client = Redisson.create(config);
        log.info("yicore.redis.enabled=true → RedissonClient address={}", address);
        return client;
    }

    @Bean(destroyMethod = "")
    public RedissonCacheOps redissonCacheOps(RedissonClient redissonClient) {
        RedissonCacheOps ops = new RedissonCacheOps(redissonClient);
        CacheOpsHolder.set(ops);
        log.info("yicore.redis.enabled=true → CacheOpsHolder = RedissonCacheOps");
        return ops;
    }

    /**
     * RedissonClient 关闭（destroyMethod="shutdown"）后桥接回内存实现：
     * 停机窗口内残留任务不再命中已关闭的 client。
     */
    @PreDestroy
    public void resetCacheOpsHolder() {
        CacheOpsHolder.resetToMemory();
        log.info("RedissonClient shut down → CacheOpsHolder = MemoryCacheOps");
    }
}
