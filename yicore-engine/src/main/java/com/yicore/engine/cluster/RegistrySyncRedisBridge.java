/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.cluster;

import com.yicore.common.cache.CacheOpsHolder;

import java.util.function.Consumer;

/** Redis boundary dedicated to revisioned Registry wake-up events. */
public class RegistrySyncRedisBridge {
    public void publish(String channel, RegistrySyncEvent event) {
        CacheOpsHolder.get().publish(channel, event);
    }

    public void subscribe(String channel, Consumer<RegistrySyncEvent> consumer) {
        CacheOpsHolder.get().subscribe(channel, RegistrySyncEvent.class, consumer);
    }
}
