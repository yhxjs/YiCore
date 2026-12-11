/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.trace;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Bounded retry queue backed by a durable execution finalization journal. */
public final class ExecutionFinalizationQueue {
    private static final Logger log = LoggerFactory.getLogger(ExecutionFinalizationQueue.class);

    @FunctionalInterface
    public interface Finalizer {
        boolean finalizeExecution(ExecutionFinalizationCommand command);
    }

    /** journal 自动重试期限；到期仍先补写，失败后隔离保留供人工恢复。 */
    public static final Duration DEFAULT_JOURNAL_MAX_AGE = Duration.ofDays(7);
    /** journal 上限为内存容量的 16 倍；容量预留计入上限，满时拒绝新执行。 */
    public static final int JOURNAL_MAX_FILES_FACTOR = 16;
    private static final long MAX_BACKOFF_MS = 60_000L;

    private final int capacity;
    private final int maxRetries;
    private final Duration journalMaxAge;
    private final Finalizer finalizer;
    private final Clock clock;
    private final ExecutionFinalizationJournal journal;
    private final ArrayDeque<Entry> pending = new ArrayDeque<>();
    private final Map<String, Entry> inFlight = new HashMap<>();
    private final Map<String, Reservation> reservations = new HashMap<>();
    private boolean retryRunning;
    private long lastRetryFailureLogAtMillis;

    public ExecutionFinalizationQueue(int capacity, int maxRetries, Finalizer finalizer,
                                      Clock clock, ExecutionFinalizationJournal journal) {
        this(capacity, maxRetries, finalizer, clock, journal, DEFAULT_JOURNAL_MAX_AGE);
    }

    public ExecutionFinalizationQueue(int capacity, int maxRetries, Finalizer finalizer,
                                      Clock clock, ExecutionFinalizationJournal journal,
                                      Duration journalMaxAge) {
        if (capacity <= 0 || maxRetries <= 0) {
            throw new IllegalArgumentException("finalization queue limits must be positive");
        }
        if (journalMaxAge == null || journalMaxAge.isZero() || journalMaxAge.isNegative()) {
            throw new IllegalArgumentException("journal max age must be positive");
        }
        this.capacity = capacity;
        this.maxRetries = maxRetries;
        this.journalMaxAge = journalMaxAge;
        this.finalizer = Objects.requireNonNull(finalizer, "finalizer");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.journal = Objects.requireNonNull(journal, "journal");
        restorePending();
    }

    public interface Reservation extends AutoCloseable {
        @Override
        void close();
    }

    /** 在业务执行前预留一个补写位置，关闭或成功入队时释放预留。 */
    public synchronized Reservation reserve(String traceId) {
        Objects.requireNonNull(traceId, "traceId");
        int used = journal.size();
        if (reservations.containsKey(traceId) || used + reservations.size() >= storageCapacity()) {
            return null;
        }
        Reservation reservation = new Reservation() {
            @Override
            public void close() {
                synchronized (ExecutionFinalizationQueue.this) {
                    reservations.remove(traceId, this);
                }
            }
        };
        reservations.put(traceId, reservation);
        return reservation;
    }

    private int storageCapacity() {
        return Math.multiplyExact(capacity, JOURNAL_MAX_FILES_FACTOR);
    }

    public synchronized boolean enqueue(ExecutionFinalizationCommand command) {
        Objects.requireNonNull(command, "command");
        int otherReservations = reservations.size() - (reservations.containsKey(command.traceId()) ? 1 : 0);
        if (!journal.save(command, storageCapacity() - otherReservations)) {
            return false;
        }
        reservations.remove(command.traceId());
        Entry existing = pendingEntry(command.traceId());
        if (existing != null) {
            pending.remove(existing);
            pending.addLast(new Entry(command, existing.attempts(), command.completedAt().plus(journalMaxAge), existing.retryAt()));
            return true;
        }
        Entry running = inFlight.get(command.traceId());
        if (running != null) {
            pending.addLast(new Entry(command, running.attempts(), command.completedAt().plus(journalMaxAge), running.retryAt()));
            return true;
        }
        if (traceCount() >= capacity) {
            return true;
        }
        Instant now = clock.instant();
        Instant deadline = command.completedAt().plus(journalMaxAge);
        pending.addLast(new Entry(command, 0, deadline, now));
        return true;
    }

    @Scheduled(fixedDelayString = "${yicore.execution.finalization-retry-delay-ms:1000}")
    public int retryPending() {
        restorePending();
        int count = beginRetry();
        if (count < 0) {
            return 0;
        }
        int completed = 0;
        try {
            int deferred = 0;
            for (int index = 0; index < count; index++) {
                Entry entry = takeNext();
                if (entry == null) {
                    break;
                }
                Instant now = clock.instant();
                // 失败退避：未到下次尝试时间就放回队尾；本轮对每个条目只看一次。
                if (now.isBefore(entry.retryAt())) {
                    requeueEntry(entry);
                    deferred++;
                    if (deferred >= count) {
                        break;
                    }
                    continue;
                }
                boolean success = false;
                try {
                    success = finalizer.finalizeExecution(entry.command());
                } catch (RuntimeException failure) {
                    long nowMillis = System.currentTimeMillis();
                    if (nowMillis - lastRetryFailureLogAtMillis >= 60_000L) {
                        lastRetryFailureLogAtMillis = nowMillis;
                        log.warn("Execution finalization attempt failed (will retry with backoff): traceId={}",
                                entry.command().traceId(), failure);
                    }
                }
                if (success) {
                    if (complete(entry)) {
                        completed++;
                    }
                    continue;
                }
                int attempts = entry.attempts() + 1;
                if (!now.isBefore(entry.deadline())) {
                    quarantineExpired(entry, attempts, now);
                    continue;
                }
                if (attempts == maxRetries) {
                    long nowMillis = System.currentTimeMillis();
                    if (nowMillis - lastRetryFailureLogAtMillis >= 60_000L) {
                        lastRetryFailureLogAtMillis = nowMillis;
                        log.warn("Execution finalization exceeding {} retries, backing off traceId={}",
                                maxRetries, entry.command().traceId());
                    }
                }
                requeueWithBackoff(entry, attempts, now);
            }
            return completed;
        } finally {
            endRetry();
        }
    }

    public synchronized int size() {
        return pending.size();
    }

    private synchronized int beginRetry() {
        if (retryRunning) {
            return -1;
        }
        retryRunning = true;
        return pending.size();
    }

    private synchronized void endRetry() {
        retryRunning = false;
    }

    private synchronized Entry takeNext() {
        Entry entry = pending.pollFirst();
        if (entry != null) {
            inFlight.put(entry.command().traceId(), entry);
        }
        return entry;
    }

    private synchronized boolean complete(Entry entry) {
        try {
            journal.remove(entry.command());
        } catch (IllegalStateException failure) {
            log.warn("Execution finalization journal cleanup failed traceId={}: {}",
                    entry.command().traceId(), failure.getMessage(), failure);
            requeueEntry(entry);
            return false;
        }
        inFlight.remove(entry.command().traceId());
        return true;
    }

    private synchronized void restorePending() {
        Set<String> loadedTraceIds = new HashSet<>(inFlight.keySet());
        pending.forEach(entry -> loadedTraceIds.add(entry.command().traceId()));
        int remaining = capacity - loadedTraceIds.size();
        if (remaining <= 0) {
            return;
        }
        for (ExecutionFinalizationCommand command : journal.load(remaining, loadedTraceIds)) {
            Instant now = clock.instant();
            Entry entry = new Entry(command, 0, command.completedAt().plus(journalMaxAge), now);
            pending.addLast(entry);
        }
    }

    private synchronized void quarantineExpired(Entry entry, int attempts, Instant now) {
        try {
            journal.quarantineExpired(entry.command());
            inFlight.remove(entry.command().traceId());
        } catch (IllegalStateException failure) {
            log.warn("Execution finalization quarantine failed; result retained traceId={}",
                    entry.command().traceId(), failure);
            requeueWithBackoff(entry, attempts, now);
        }
    }

    private void requeueWithBackoff(Entry entry, int attempts, Instant now) {
        long backoffMs = Math.min(MAX_BACKOFF_MS, 1_000L << Math.min(attempts, 6));
        Instant retryAt = now.plusMillis(backoffMs);
        synchronized (this) {
            String traceId = entry.command().traceId();
            inFlight.remove(traceId);
            Entry replacement = pendingEntry(traceId);
            if (replacement == null) {
                pending.addLast(new Entry(entry.command(), attempts, entry.deadline(), retryAt));
                return;
            }
            pending.remove(replacement);
            pending.addLast(new Entry(replacement.command(), attempts,
                    replacement.command().completedAt().plus(journalMaxAge), retryAt));
        }
    }

    private void requeueEntry(Entry entry) {
        synchronized (this) {
            String traceId = entry.command().traceId();
            inFlight.remove(traceId);
            if (pendingEntry(traceId) == null) {
                pending.addLast(entry);
            }
        }
    }

    private Entry pendingEntry(String traceId) {
        return pending.stream()
                .filter(entry -> entry.command().traceId().equals(traceId))
                .findFirst()
                .orElse(null);
    }

    private int traceCount() {
        Set<String> traceIds = new HashSet<>(inFlight.keySet());
        pending.forEach(entry -> traceIds.add(entry.command().traceId()));
        return traceIds.size();
    }

    private record Entry(ExecutionFinalizationCommand command, int attempts, Instant deadline,
                         Instant retryAt) {
    }
}
