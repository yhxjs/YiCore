/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.common.cache;

import org.redisson.api.RedissonClient;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * 进程内发布订阅；调用 {@link #client()} 抛出 {@link IllegalStateException}。
 */
public class MemoryCacheOps implements CacheOps {

    private static final System.Logger LOG = System.getLogger(MemoryCacheOps.class.getName());

    private final ConcurrentHashMap<String, CopyOnWriteArrayList<TypedListener<?>>> listeners =
            new ConcurrentHashMap<>();

    @Override
    public RedissonClient client() {
        throw new IllegalStateException(
                "cache backend shutting down: MemoryCacheOps has no RedissonClient");
    }

    @Override
    public <T> void publish(String channel, T msg) {
        List<TypedListener<?>> list = listeners.get(channel);
        if (list == null || list.isEmpty()) {
            return;
        }
        for (TypedListener<?> listener : list) {
            try {
                listener.tryAccept(msg);
            } catch (RuntimeException failure) {
                // 与 RedissonCacheOps（RTopic 对每个 listener 独立捕获）语义对齐：
                // 单个订阅者异常不得中断同频道其余订阅者的投递。
                LOG.log(System.Logger.Level.WARNING,
                        "pub/sub listener failed on channel " + channel, failure);
            }
        }
    }

    /**
     * 注意：本实现没有退订 API，对同一 channel 重复 subscribe 会在监听列表中累积
     * 重复条目（每条都会收到一次消息），调用方须保证每 channel 只订阅一次。
     */
    @Override
    public <T> void subscribe(String channel, Class<T> clazz, Consumer<T> consumer) {
        listeners
                .computeIfAbsent(channel, k -> new CopyOnWriteArrayList<>())
                .add(new TypedListener<>(clazz, consumer));
    }

    private record TypedListener<T>(Class<T> clazz, Consumer<T> consumer) {
        void tryAccept(Object msg) {
            if (clazz.isInstance(msg)) {
                consumer.accept(clazz.cast(msg));
            }
        }
    }
}
