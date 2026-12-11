/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.redisson.api.RBucket;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.Objects;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 基于 Redisson 的幂等存储。
 *
 * <p>统一 {@link StringCodec} + 扁平 JSON 字符串，避免全局 Jackson 多态 codec。</p>
 */
public class RedissonYcIdempotencyStore implements YcIdempotencyStore {

    private static final Logger log = LoggerFactory.getLogger(RedissonYcIdempotencyStore.class);

    static final String KEY_PREFIX = "yc:exec:idem:";

    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final String COMPLETE_IF_MATCHING = """
            if redis.call('get', KEYS[1]) ~= ARGV[1] then return 0 end
            redis.call('psetex', KEYS[1], ARGV[3], ARGV[2])
            return 1
            """;

    private final RedissonClient client;

    public RedissonYcIdempotencyStore(RedissonClient client) {
        this.client = Objects.requireNonNull(client, "client");
    }

    static String redisKey(String key) {
        return KEY_PREFIX + key;
    }

    private RBucket<String> bucket(String key) {
        return client.getBucket(redisKey(key), StringCodec.INSTANCE);
    }

    @Override
    public boolean tryBegin(String key, IdempotencyRecord pending, Duration ttl) {
        try {
            RBucket<String> b = bucket(key);
            return b.trySet(toJson(pending), ttl.toSeconds(), TimeUnit.SECONDS);
        } catch (Exception e) {
            log.error("YcIdempotency tryBegin failed, keyRef={}",
                    WebhookIdempotencyKey.reference(key), e);
            throw new YcIdempotencyStoreException(
                    "idempotency reservation failed for keyRef="
                            + WebhookIdempotencyKey.reference(key), e);
        }
    }

    @Override
    public IdempotencyRecord get(String key) {
        try {
            RBucket<String> b = bucket(key);
            return parseJson(b.get());
        } catch (Exception e) {
            log.error("YcIdempotency get failed, keyRef={}",
                    WebhookIdempotencyKey.reference(key), e);
            throw new YcIdempotencyStoreException(
                    "idempotency read failed for keyRef="
                            + WebhookIdempotencyKey.reference(key), e);
        }
    }

    @Override
    public void complete(String key, IdempotencyRecord finalRecord, Duration ttl) {
        try {
            RBucket<String> b = bucket(key);
            String expected = b.get();
            IdempotencyRecord current = parseJson(expected);
            if (current == null || finalRecord.getExecId() == null
                    || !finalRecord.getExecId().equals(current.getExecId())
                    || !("ACCEPTED".equals(current.getStatus()) || "PENDING".equals(current.getStatus()))) {
                throw new YcIdempotencyStoreException("idempotency reservation is no longer owned", null);
            }
            // Compare the entire JSON snapshot, avoiding Lua's loss of precision for BIGINT execId.
            Number updated = client.getScript(StringCodec.INSTANCE).eval(
                    RScript.Mode.READ_WRITE, COMPLETE_IF_MATCHING, RScript.ReturnType.INTEGER,
                    List.of(redisKey(key)), expected, toJson(finalRecord), ttl.toMillis());
            if (updated == null || updated.longValue() != 1) {
                throw new YcIdempotencyStoreException("idempotency reservation is no longer owned", null);
            }
        } catch (Exception e) {
            log.error("YcIdempotency complete failed, keyRef={}",
                    WebhookIdempotencyKey.reference(key), e);
            throw new YcIdempotencyStoreException(
                    "idempotency completion failed for keyRef="
                            + WebhookIdempotencyKey.reference(key), e);
        }
    }

    @Override
    public void remove(String key) {
        try {
            RBucket<String> b = bucket(key);
            b.delete();
        } catch (Exception e) {
            log.error("YcIdempotency remove failed, keyRef={}",
                    WebhookIdempotencyKey.reference(key), e);
            throw new YcIdempotencyStoreException(
                    "idempotency cleanup failed for keyRef="
                            + WebhookIdempotencyKey.reference(key), e);
        }
    }

    static String toJson(IdempotencyRecord record) {
        try {
            return JSON.writeValueAsString(record);
        } catch (Exception e) {
            throw new IllegalStateException("serialize IdempotencyRecord failed", e);
        }
    }

    static IdempotencyRecord parseJson(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            return Objects.requireNonNull(JSON.readValue(raw, IdempotencyRecord.class),
                    "idempotency record must be a JSON object");
        } catch (Exception e) {
            throw new YcIdempotencyStoreException("idempotency record is malformed", e);
        }
    }
}
