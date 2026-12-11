/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.common.cache;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.awaitility.Awaitility.await;

/**
 * RedissonCacheOps 的真实 Redis 行为测试：验证 pub/sub 投递、序列化往返与 client 获取。
 * 门禁：-Dyicore.redis.it=true（CI 提供 Redis 服务容器）。
 */
@EnabledIfSystemProperty(named = "yicore.redis.it", matches = "true")
class RedissonCacheOpsRedisIntegrationTest {

    private static final String ADDRESS = System.getProperty(
            "yicore.redis.address", "redis://127.0.0.1:6379");
    private static final String PASSWORD = System.getProperty("yicore.redis.password", "");

    private static RedissonClient client;
    private static RedissonCacheOps cacheOps;

    @BeforeAll
    static void connect() {
        Config config = new Config();
        config.useSingleServer()
                .setAddress(ADDRESS)
                .setPassword(PASSWORD.isBlank() ? null : PASSWORD)
                .setDatabase(15);
        client = Redisson.create(config);
        cacheOps = new RedissonCacheOps(client);
    }

    @AfterAll
    static void shutdown() {
        if (client != null) {
            client.shutdown();
        }
    }

    @Test
    void clientReturnsNonNullRedissonClient() {
        assertNotNull(cacheOps.client());
    }

    @Test
    void publishAndSubscribeDeliversStringMessage() throws Exception {
        String channel = "yc:test:cacheops:string:" + UUID.randomUUID();
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<String> received = new AtomicReference<>();

        cacheOps.subscribe(channel, String.class, msg -> {
            received.set(msg);
            latch.countDown();
        });
        // 订阅注册与 listener 生效之间有毫秒级窗口，先等待再发布
        Thread.sleep(200);
        cacheOps.publish(channel, "hello-cacheops");

        assertTrue(latch.await(5, TimeUnit.SECONDS), "message should be delivered within 5s");
        assertEquals("hello-cacheops", received.get());
    }

    @Test
    void publishAndSubscribeDeliversPojoMessage() throws Exception {
        String channel = "yc:test:cacheops:pojo:" + UUID.randomUUID();
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<TestEvent> received = new AtomicReference<>();

        cacheOps.subscribe(channel, TestEvent.class, msg -> {
            received.set(msg);
            latch.countDown();
        });
        Thread.sleep(200);
        TestEvent sent = new TestEvent("chain-1", 42L);
        cacheOps.publish(channel, sent);

        assertTrue(latch.await(5, TimeUnit.SECONDS), "POJO message should be delivered within 5s");
        assertNotNull(received.get());
        assertEquals("chain-1", received.get().name());
        assertEquals(42L, received.get().version());
    }

    @Test
    void publishToChannelWithNoSubscribersDoesNotThrow() {
        String channel = "yc:test:cacheops:nolistener:" + UUID.randomUUID();
        cacheOps.publish(channel, "no-listener");
    }

    @Test
    void multipleSubscribersReceiveSameMessage() throws Exception {
        String channel = "yc:test:cacheops:fanout:" + UUID.randomUUID();
        CountDownLatch latch = new CountDownLatch(2);
        AtomicReference<String> received1 = new AtomicReference<>();
        AtomicReference<String> received2 = new AtomicReference<>();

        cacheOps.subscribe(channel, String.class, msg -> {
            received1.set(msg);
            latch.countDown();
        });
        cacheOps.subscribe(channel, String.class, msg -> {
            received2.set(msg);
            latch.countDown();
        });
        Thread.sleep(200);
        cacheOps.publish(channel, "fanout-msg");

        assertTrue(latch.await(5, TimeUnit.SECONDS), "both subscribers should receive the message");
        assertEquals("fanout-msg", received1.get());
        assertEquals("fanout-msg", received2.get());
    }

    /** 简单 POJO 用于验证序列化往返 */
    public record TestEvent(String name, long version) {
    }
}
