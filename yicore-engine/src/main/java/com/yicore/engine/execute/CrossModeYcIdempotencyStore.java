/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute;

import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.mapper.YcExecutionJobMapper;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.Objects;

/** Serializes synchronous reservations with asynchronous admission, across both storage backends. */
public final class CrossModeYcIdempotencyStore implements YcIdempotencyStore {

    private final YcIdempotencyStore delegate;
    private final YcExecutionJobMapper jobs;
    private final TransactionTemplate transactions;

    public CrossModeYcIdempotencyStore(YcIdempotencyStore delegate, YcExecutionJobMapper jobs,
                                     PlatformTransactionManager transactionManager) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.jobs = Objects.requireNonNull(jobs, "jobs");
        transactions = new TransactionTemplate(transactionManager);
        // Commit the reservation before business execution, even if the caller has an outer transaction.
        transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    public boolean tryBegin(String key, IdempotencyRecord pending, Duration ttl) {
        try {
            return Boolean.TRUE.equals(transactions.execute(status -> {
                if (!Integer.valueOf(1).equals(jobs.lockAdmission())) {
                    throw new EnginePlatformException(EngineErrorCode.REGISTRY_UNAVAILABLE,
                            "幂等受理锁不可用，请稍后重试");
                }
                if (jobs.selectByDedupKeyCurrent(key) != null) {
                    throw new EnginePlatformException(EngineErrorCode.CONCURRENT_MODIFICATION,
                            "该幂等键已用于异步执行，请保持原执行模式");
                }
                return delegate.tryBegin(key, pending, ttl);
            }));
        } catch (EnginePlatformException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            // A missing cross-mode decision must never be converted into fail-open execution.
            throw new EnginePlatformException(EngineErrorCode.REGISTRY_UNAVAILABLE,
                    "幂等受理失败，请稍后重试", failure);
        }
    }

    @Override
    public IdempotencyRecord get(String key) {
        try {
            return delegate.get(key);
        } catch (RuntimeException failure) {
            throw new EnginePlatformException(EngineErrorCode.REGISTRY_UNAVAILABLE,
                    "幂等状态不可用，请稍后重试", failure);
        }
    }

    @Override
    public IdempotencyRecord getForAdmission(String key) {
        try {
            // Keep the current read on the caller's locked connection; no nested transaction/connection.
            return delegate.getForAdmission(key);
        } catch (RuntimeException failure) {
            throw new EnginePlatformException(EngineErrorCode.REGISTRY_UNAVAILABLE,
                    "幂等状态不可用，请稍后重试", failure);
        }
    }

    @Override
    public void complete(String key, IdempotencyRecord record, Duration ttl) {
        delegate.complete(key, record, ttl);
    }

    @Override
    public void remove(String key) {
        delegate.remove(key);
    }

    /** Preserve the DB backend's bounded cleanup when it is held inside this decorator. */
    @Scheduled(fixedDelayString = "${yicore.webhook-idempotency.cleanup-delay-ms:3600000}")
    public void cleanupExpired() {
        if (delegate instanceof DbYcIdempotencyStore database) {
            database.cleanupExpired();
        }
    }
}
