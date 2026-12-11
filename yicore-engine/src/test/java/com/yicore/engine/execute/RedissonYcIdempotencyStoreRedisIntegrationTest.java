/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.redisson.config.Config;

import java.time.Duration;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.awaitility.Awaitility.await;

@EnabledIfSystemProperty(named = "yicore.redis.it", matches = "true")
class RedissonYcIdempotencyStoreRedisIntegrationTest {
    private static RedissonClient client;
    private RedissonYcIdempotencyStore store;
    private String key;

    @BeforeAll
    static void connect() {
        Config config = new Config();
        config.useSingleServer().setAddress(System.getProperty("yicore.redis.address", "redis://127.0.0.1:6379"))
                .setDatabase(14);
        client = Redisson.create(config);
    }

    @AfterAll
    static void shutdown() { client.shutdown(); }

    @BeforeEach
    void setUp() {
        store = new RedissonYcIdempotencyStore(client);
        key = "audit-it-" + UUID.randomUUID();
    }

    @AfterEach
    void cleanUp() { store.remove(key); }

    @Test
    void oldOwnerCannotOverwriteNewReservationWithAdjacentBigintIds() {
        long firstId = 9_007_199_254_740_992L;
        assertTrue(store.tryBegin(key, record(firstId, "ACCEPTED"), Duration.ofMinutes(1)));
        client.getBucket(RedissonYcIdempotencyStore.redisKey(key), StringCodec.INSTANCE)
                .expire(Duration.ofMillis(1));
        await().atMost(Duration.ofSeconds(2)).until(() -> store.get(key) == null);
        var next = record(firstId + 1, "ACCEPTED");
        assertTrue(store.tryBegin(key, next, Duration.ofMinutes(1)));
        assertThrows(YcIdempotencyStoreException.class,
                () -> store.complete(key, record(firstId, "SUCCESS"), Duration.ofMinutes(1)));
        assertEquals(next, store.get(key));
        var result = record(firstId + 1, "SUCCESS");
        store.complete(key, result, Duration.ofMinutes(2));
        assertEquals(result, store.get(key));
        assertTrue(client.getBucket(RedissonYcIdempotencyStore.redisKey(key)).remainTimeToLive() > 60_000);
        assertThrows(YcIdempotencyStoreException.class,
                () -> store.complete(key, record(firstId + 1, "FAILED"), Duration.ofMinutes(1)));
        assertEquals(result, store.get(key));
    }

    @Test
    void completionCannotCreateAMissingReservation() {
        assertThrows(YcIdempotencyStoreException.class,
                () -> store.complete(key, record(1L, "SUCCESS"), Duration.ofMinutes(1)));
        assertNull(store.get(key));
    }

    @Test
    void malformedStoredPayloadsAreRejectedWithoutChangingTheReservation() {
        var bucket = client.<String>getBucket(RedissonYcIdempotencyStore.redisKey(key), StringCodec.INSTANCE);
        for (String raw : java.util.List.of("", " ", "null", RedissonYcIdempotencyStore.toJson(record(1L, "ACCEPTED")) + " {}")) {
            store.remove(key);
            assertTrue(bucket.trySet(raw, 60, java.util.concurrent.TimeUnit.SECONDS));

            assertThrows(YcIdempotencyStoreException.class, () -> store.get(key));
            assertThrows(YcIdempotencyStoreException.class,
                    () -> store.complete(key, record(1L, "SUCCESS"), Duration.ofMinutes(1)));
            assertEquals(raw, bucket.get());
        }
    }

    @Test
    void pendingReservationStillCompletes() {
        assertTrue(store.tryBegin(key, record(1L, "PENDING"), Duration.ofMinutes(1)));
        var result = record(1L, "SUCCESS");

        store.complete(key, result, Duration.ofMinutes(1));

        assertEquals(result, store.get(key));
    }

    private static IdempotencyRecord record(long id, String status) {
        var record = new IdempotencyRecord();
        record.setTraceId("trace-" + id);
        record.setExecId(id);
        record.setStatus(status);
        return record;
    }
}
