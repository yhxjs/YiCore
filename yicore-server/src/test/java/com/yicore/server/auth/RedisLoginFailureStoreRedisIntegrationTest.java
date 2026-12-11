/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.auth;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;

import java.time.Duration;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.awaitility.Awaitility.await;
import java.util.concurrent.TimeUnit;

@EnabledIfSystemProperty(named = "yicore.redis.it", matches = "true")
class RedisLoginFailureStoreRedisIntegrationTest {

    private static final String ADDRESS = System.getProperty(
            "yicore.redis.address", "redis://127.0.0.1:6379");
    private static final String PASSWORD = System.getProperty("yicore.redis.password", "");

    private static RedissonClient client;

    @BeforeAll
    static void connect() {
        Config config = new Config();
        config.useSingleServer()
                .setAddress(ADDRESS)
                .setPassword(PASSWORD.isBlank() ? null : PASSWORD)
                // 独立库隔离测试键，避免污染共享实例
                .setDatabase(15);
        client = Redisson.create(config);
    }

    @AfterAll
    static void shutdown() {
        if (client != null) {
            client.shutdown();
        }
    }

    @Test
    void incrementsCountDownExpireWindowAndRemoves() throws InterruptedException {
        RedisLoginFailureStore store = new RedisLoginFailureStore(client, Duration.ofMillis(300));
        String key = "yc:auth:login-protection:window:" + UUID.randomUUID();
        try {
            assertEquals(0, store.failures(key));
            assertEquals(1, store.increment(key));
            assertEquals(2, store.increment(key));
            assertEquals(2, store.failures(key));
            // 计数键必须带窗口 TTL，防止永久锁定
            assertTrue(client.getBucket(key).remainTimeToLive() > 0,
                    "increment must arm the expiry window");
            // Awaitility 有界等待窗口过期（过期时间有毫秒级抖动，固定 sleep 易假阴性）
            await().atMost(5, TimeUnit.SECONDS).until(() -> store.failures(key) == 0);
            assertEquals(1, store.increment(key), "counter restarts after the window");
        } finally {
            store.remove(key);
        }
        assertEquals(0, store.failures(key));
    }

    @Test
    void generationAdvancesMonotonicallyWithoutExpiry() {
        RedisLoginFailureStore store = new RedisLoginFailureStore(client, Duration.ofMinutes(15));
        String key = "yc:auth:login-protection:generation:" + UUID.randomUUID();
        try {
            assertEquals(0, store.generation(key));
            assertEquals(1, store.advanceGeneration(key));
            assertEquals(2, store.advanceGeneration(key));
            assertEquals(2, store.generation(key));
            // 代际键必须不过期：过期会让"解锁后重置历史"的防护被静默绕过
            assertEquals(-1L, client.getBucket(key).remainTimeToLive(),
                    "generation key must not expire");
        } finally {
            store.remove(key);
        }
    }
}
