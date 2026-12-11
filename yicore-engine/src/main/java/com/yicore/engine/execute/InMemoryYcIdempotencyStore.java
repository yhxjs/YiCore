/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute;

import java.time.Duration;
import java.util.Comparator;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;

/** Process-local idempotency storage for single-instance deployments without Redis. */
public final class InMemoryYcIdempotencyStore implements YcIdempotencyStore {

    /**
     * 条目容量上限：到期淘汰后仍超限时 tryBegin 拒绝新键（fail-closed），
     * 防止持有有效凭证的调用方在 TTL 窗口内以唯一 key 高频投递造成无界内存增长。
     */
    private static final int MAX_ENTRIES = 10_000;

    private final ConcurrentMap<String, Entry> entries = new ConcurrentHashMap<>();

    /** 当前条目数（含未过期的等待中记录）；诊断/测试用途。 */
    synchronized int size() {
        return entries.size();
    }
    private final PriorityQueue<ExpiryToken> expirations = new PriorityQueue<>(
            Comparator.comparingLong(token -> token.entry().expiresAtNanos()));
    private final ReentrantLock expirationLock = new ReentrantLock();
    private final LongSupplier ticker;

    public InMemoryYcIdempotencyStore() {
        this(System::nanoTime);
    }

    InMemoryYcIdempotencyStore(LongSupplier ticker) {
        this.ticker = Objects.requireNonNull(ticker, "ticker");
    }

    @Override
    public boolean tryBegin(String key, IdempotencyRecord pending, Duration ttl) {
        long now = ticker.getAsLong();
        evictExpired(now);
        if (entries.size() >= MAX_ENTRIES && !entries.containsKey(key)) {
            return false;
        }
        long expiresAt = expiresAt(now, ttl);
        AtomicReference<Entry> inserted = new AtomicReference<>();
        entries.compute(key, (ignored, current) -> {
            if (current == null || current.expiredAt(now)) {
                Entry replacement = new Entry(copy(pending), expiresAt);
                inserted.set(replacement);
                return replacement;
            }
            return current;
        });
        Entry replacement = inserted.get();
        if (replacement == null) {
            return false;
        }
        scheduleExpiry(key, replacement);
        return true;
    }

    @Override
    public IdempotencyRecord get(String key) {
        long now = ticker.getAsLong();
        evictExpired(now);
        Entry entry = entries.get(key);
        if (entry == null) {
            return null;
        }
        if (entry.expiredAt(now)) {
            entries.remove(key, entry);
            return null;
        }
        return copy(entry.record());
    }

    @Override
    public void complete(String key, IdempotencyRecord finalRecord, Duration ttl) {
        long now = ticker.getAsLong();
        evictExpired(now);
        Entry entry = new Entry(copy(finalRecord), expiresAt(now, ttl));
        AtomicReference<Entry> completed = new AtomicReference<>();
        entries.computeIfPresent(key, (ignored, current) -> {
            if (!current.expiredAt(now)
                    && finalRecord.getExecId() != null
                    && finalRecord.getExecId().equals(current.record().getExecId())
                    && ("ACCEPTED".equals(current.record().getStatus())
                    || "PENDING".equals(current.record().getStatus()))) {
                completed.set(entry);
                return entry;
            }
            return current;
        });
        if (completed.get() == null) {
            throw new YcIdempotencyStoreException("idempotency reservation is no longer owned", null);
        }
        scheduleExpiry(key, entry);
    }

    @Override
    public void remove(String key) {
        evictExpired(ticker.getAsLong());
        entries.remove(key);
    }

    private void scheduleExpiry(String key, Entry entry) {
        expirationLock.lock();
        try {
            expirations.add(new ExpiryToken(key, entry));
        } finally {
            expirationLock.unlock();
        }
    }

    private void evictExpired(long now) {
        expirationLock.lock();
        try {
            ExpiryToken token;
            while ((token = expirations.peek()) != null && token.entry().expiredAt(now)) {
                expirations.poll();
                ExpiryToken expired = token;
                entries.computeIfPresent(expired.key(), (key, current) ->
                        current == expired.entry() ? null : current);
            }
        } finally {
            expirationLock.unlock();
        }
    }

    private static long expiresAt(long now, Duration ttl) {
        Objects.requireNonNull(ttl, "ttl");
        if (ttl.isZero() || ttl.isNegative()) {
            throw new IllegalArgumentException("ttl must be positive");
        }
        return now + ttl.toNanos();
    }

    private static IdempotencyRecord copy(IdempotencyRecord source) {
        Objects.requireNonNull(source, "record");
        IdempotencyRecord target = new IdempotencyRecord();
        target.setTraceId(source.getTraceId());
        target.setExecId(source.getExecId());
        target.setStatus(source.getStatus());
        target.setSuccess(source.getSuccess());
        target.setMessage(source.getMessage());
        target.setDurationMs(source.getDurationMs());
        target.setChainName(source.getChainName());
        return target;
    }

    private record Entry(IdempotencyRecord record, long expiresAtNanos) {
        private boolean expiredAt(long now) {
            return now - expiresAtNanos >= 0;
        }
    }

    private record ExpiryToken(String key, Entry entry) {
    }
}
