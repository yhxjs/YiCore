/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.common.cache;

import org.redisson.api.RedissonClient;

import java.util.function.Consumer;

/**
 * 发布订阅与 Redis 客户端访问；Memory 用于单进程，Redisson 用于集群。
 */
public interface CacheOps {

    /**
     * 获取底层 Redisson 客户端。
     * Memory 实现抛 {@link IllegalStateException}（无 Redis / 停机窗口内 fail-closed，
     * 不应启用需 client 的能力）。
     */
    RedissonClient client();

    <T> void publish(String channel, T msg);

    <T> void subscribe(String channel, Class<T> clazz, Consumer<T> consumer);
}
