/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute;

import com.yicore.engine.mapper.YcWebhookIdempotencyMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.Duration;
import java.util.Objects;

/**
 * 基于 MySQL 的幂等存储：Redis 关闭形态下取代 InMemoryYcIdempotencyStore。
 *
 * <p>InMemory 实现是进程内各自幂等，多实例部署下同一幂等键会在不同 JVM 各自
 * tryBegin 成功，重复投递即重复执行链（重复副作用）；DB 后端以单表条件插入
 * （PRIMARY KEY + expires_at 条件更新）保证跨实例正确。</p>
 */
public class DbYcIdempotencyStore implements YcIdempotencyStore {

    private static final Logger log = LoggerFactory.getLogger(DbYcIdempotencyStore.class);
    private static final int MAX_CLEANUP_BATCHES = 100;

    private final YcWebhookIdempotencyMapper mapper;

    public DbYcIdempotencyStore(YcWebhookIdempotencyMapper mapper) {
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    @Override
    public boolean tryBegin(String key, IdempotencyRecord pending, Duration ttl) {
        try {
            long seconds = ttlSeconds(ttl);
            if (mapper.replaceExpired(key, pending, seconds) == 1) {
                return true;
            }
            return mapper.insertIfAbsent(key, pending, seconds) == 1;
        } catch (org.springframework.dao.DuplicateKeyException alreadyTaken) {
            return false;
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
            return mapper.selectLive(key);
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
            if (mapper.complete(key, finalRecord, ttlSeconds(ttl)) > 0) {
                return;
            }
            throw new YcIdempotencyStoreException("idempotency reservation is no longer owned", null);
        } catch (Exception e) {
            log.error("YcIdempotency complete failed, keyRef={}",
                    WebhookIdempotencyKey.reference(key), e);
            throw new YcIdempotencyStoreException(
                    "idempotency completion failed for keyRef="
                            + WebhookIdempotencyKey.reference(key), e);
        }
    }

    @Override
    public IdempotencyRecord getForAdmission(String key) {
        try {
            return mapper.selectLiveCurrent(key);
        } catch (RuntimeException failure) {
            throw new YcIdempotencyStoreException("idempotency admission read failed for keyRef="
                    + WebhookIdempotencyKey.reference(key), failure);
        }
    }

    @Override
    public void remove(String key) {
        try {
            mapper.deleteByKey(key);
        } catch (Exception e) {
            log.error("YcIdempotency remove failed, keyRef={}",
                    WebhookIdempotencyKey.reference(key), e);
            throw new YcIdempotencyStoreException(
                    "idempotency removal failed for keyRef="
                            + WebhookIdempotencyKey.reference(key), e);
        }
    }

    /** 每轮至多 100 批，每批独立提交；不足一批时结束，积压留待下一轮。 */
    @Scheduled(fixedDelayString = "${yicore.webhook-idempotency.cleanup-delay-ms:3600000}")
    public int cleanupExpired() {
        int deleted = 0;
        try {
            for (int batch = 0; batch < MAX_CLEANUP_BATCHES; batch++) {
                int count = mapper.deleteExpired();
                deleted += count;
                if (count < YcWebhookIdempotencyMapper.CLEANUP_BATCH_SIZE) return deleted;
            }
            log.warn("YcIdempotency expired-row cleanup reached its batch budget, deleted={}", deleted);
        } catch (Exception e) {
            log.warn("YcIdempotency expired-row cleanup failed: {}", e.getMessage());
        }
        return deleted;
    }

    private static long ttlSeconds(Duration ttl) {
        if (ttl == null || ttl.isNegative() || ttl.isZero()) {
            throw new IllegalArgumentException("idempotency ttl must be positive");
        }
        return Math.max(1L, ttl.toSeconds());
    }
}
