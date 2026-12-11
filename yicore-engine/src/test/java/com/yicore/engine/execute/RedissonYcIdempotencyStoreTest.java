/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RedissonYcIdempotencyStoreTest {
    private static final String KEY = "a".repeat(64);

    private RBucket<String> bucket;
    private RedissonYcIdempotencyStore store;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        RedissonClient client = mock(RedissonClient.class);
        bucket = mock(RBucket.class);
        doReturn(bucket).when(client).getBucket(
                RedissonYcIdempotencyStore.redisKey(KEY), StringCodec.INSTANCE);
        store = new RedissonYcIdempotencyStore(client);
    }

    @Test
    void completePropagatesStorageFailure() {
        IllegalStateException redisFailure = new IllegalStateException("redis unavailable");
        when(bucket.get()).thenThrow(redisFailure);

        YcIdempotencyStoreException thrown = assertThrows(
                YcIdempotencyStoreException.class,
                () -> store.complete(KEY, record(), Duration.ofHours(24)));

        assertSame(redisFailure, thrown.getCause());
        assertFalse(thrown.getMessage().contains(KEY));
    }

    @Test
    void removePropagatesStorageFailure() {
        IllegalStateException redisFailure = new IllegalStateException("redis unavailable");
        when(bucket.delete()).thenThrow(redisFailure);

        YcIdempotencyStoreException thrown = assertThrows(
                YcIdempotencyStoreException.class,
                () -> store.remove(KEY));

        assertSame(redisFailure, thrown.getCause());
    }

    @Test
    void missingKeyReturnsNoSnapshot() {
        when(bucket.get()).thenReturn(null);

        assertNull(store.get(KEY));
    }

    @Test
    void emptyOrNullJsonIsNotAnAbsentReservation() {
        for (String raw : List.of("", " ", "null")) {
            when(bucket.get()).thenReturn(raw);

            assertThrows(YcIdempotencyStoreException.class, () -> store.get(KEY));
        }
    }

    @Test
    void trailingJsonIsNotIgnored() {
        when(bucket.get()).thenReturn(RedissonYcIdempotencyStore.toJson(record()) + " {}");

        assertThrows(YcIdempotencyStoreException.class, () -> store.get(KEY));
    }

    private static IdempotencyRecord record() {
        IdempotencyRecord record = new IdempotencyRecord();
        record.setTraceId("trace-1");
        record.setExecId(1L);
        record.setStatus("SUCCESS");
        record.setSuccess(true);
        return record;
    }
}
