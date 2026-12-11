/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.common.cache;

import org.redisson.api.RTopic;
import org.redisson.api.RedissonClient;

import java.util.function.Consumer;

public class RedissonCacheOps implements CacheOps {

    private final RedissonClient client;

    public RedissonCacheOps(RedissonClient client) {
        this.client = client;
    }

    @Override
    public RedissonClient client() {
        return client;
    }

    @Override
    public <T> void publish(String channel, T msg) {
        client.getTopic(channel).publish(msg);
    }

    @Override
    public <T> void subscribe(String channel, Class<T> clazz, Consumer<T> consumer) {
        RTopic topic = client.getTopic(channel);
        topic.addListener(clazz, (ch, msg) -> consumer.accept(msg));
    }
}
