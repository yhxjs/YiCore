/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host.pool;


import com.yicore.script.api.launch.WorkerLaunchSpec;
import com.yicore.script.host.config.WorkerPoolConfig;
import com.yicore.script.host.transport.ScriptHostFailure;
import com.yicore.script.host.transport.WorkerClient;
import com.yicore.script.host.transport.WorkerClientFactory;

import java.time.Clock;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 单语言 Worker 进程池，按执行次数、寿命和空闲时长回收进程。
 * <ul>
 *   <li>补建前预留供给，成功入池或失败取消均释放预留；生命周期迁移由 lifecycleLock 串行化。</li>
 *   <li>idle 队列与信号量采用公平模式；入队失败必须回收进程。</li>
 *   <li>关闭时先设置 closed，再排空队列；CLOSED_MARKER 唤醒等待者，终止由 reaper 兜底。</li>
 * </ul>
 */
public final class LanguageWorkerPool implements AutoCloseable {
    private static final PooledWorker CLOSED_MARKER = PooledWorker.closedMarker();

    private final String language;
    private final WorkerPoolConfig config;
    private final WorkerClientFactory clientFactory;
    private final Clock clock;
    private final ArrayBlockingQueue<PooledWorker> idle;
    private final Semaphore waiterSlots;
    private final AtomicInteger workerCount = new AtomicInteger();
    private final AtomicInteger waiterCount = new AtomicInteger();
    private final AtomicLong workerSequence = new AtomicLong();
    private final Set<PooledWorker> workers = ConcurrentHashMap.newKeySet();
    private final Set<CreationReservation> creations = ConcurrentHashMap.newKeySet();
    private final Object lifecycleLock = new Object();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final WorkerPoolMaintenance maintenance;

    public LanguageWorkerPool(
            String language,
            WorkerPoolConfig config,
            WorkerClientFactory clientFactory
    ) {
        this(language, config, clientFactory, Clock.systemUTC());
    }

    LanguageWorkerPool(
            String language,
            WorkerPoolConfig config,
            WorkerClientFactory clientFactory,
            Clock clock
    ) {
        if (!"groovy".equals(language) && !"js".equals(language)) {
            throw new IllegalArgumentException("unsupported worker language");
        }
        this.language = language;
        this.config = Objects.requireNonNull(config, "config");
        this.clientFactory = Objects.requireNonNull(clientFactory, "clientFactory");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.idle = new ArrayBlockingQueue<>(config.maxWorkersPerLanguage(), true);
        this.waiterSlots = new Semaphore(config.maxQueueSizePerLanguage(), true);
        this.maintenance = new WorkerPoolMaintenance(language, clock, this::maintain);
        try {
            ensureMinimumIdle();
            maintenance.start(config.workerIdleTimeoutMs());
        } catch (RuntimeException failure) {
            close();
            throw failure;
        }
    }

    public WorkerLease acquire() {
        requireOpen();
        PooledWorker immediate = takeUsableIdle();
        if (immediate != null) {
            return lease(immediate);
        }
        PooledWorker created = createWorker();
        if (created != null) {
            return lease(created);
        }
        return awaitWorker();
    }

    int workerCount() {
        return workerCount.get();
    }

    int waiterCount() {
        return waiterCount.get();
    }

    WorkerPoolStats stats() {
        int workers = Math.max(0, workerCount.get());
        int idleWorkers = (int) idle.stream().filter(worker -> !worker.closedMarker).count();
        idleWorkers = Math.min(workers, idleWorkers);
        return new WorkerPoolStats(
                workers, idleWorkers, Math.max(0, workers - idleWorkers), Math.max(0, waiterCount.get()));
    }

    boolean isReady() {
        // workerCount 包含尚未完成握手的创建预留，不能作为就绪能力。
        return !closed.get() && workers.stream().filter(worker -> worker.client.healthy())
                .count() >= config.minIdlePerLanguage();
    }

    void maintainNow() {
        maintenance.maintainNow();
    }

    @Override
    public void close() {
        PooledWorker[] existing;
        CreationReservation[] pendingCreations;
        synchronized (lifecycleLock) {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            pendingCreations = creations.toArray(CreationReservation[]::new);
            for (CreationReservation creation : pendingCreations) {
                cancelCreationLocked(creation);
                Thread owner = creation.owner;
                if (owner != null && owner != Thread.currentThread()) {
                    owner.interrupt();
                }
            }
            existing = workers.toArray(PooledWorker[]::new);
        }
        maintenance.shutdownNow();
        for (PooledWorker worker : existing) {
            discard(worker);
        }
        idle.clear();
        idle.offer(CLOSED_MARKER);
        maintenance.awaitShutdown(java.util.Arrays.stream(pendingCreations)
                .map(creation -> creation.finished).toArray(CountDownLatch[]::new), config.shutdownGraceMs());
    }

    private WorkerLease awaitWorker() {
        if (!waiterSlots.tryAcquire()) {
            throw ScriptHostFailure.queueTimeout();
        }
        waiterCount.incrementAndGet();
        long deadline = System.nanoTime()
                + TimeUnit.MILLISECONDS.toNanos(config.queueTimeoutMs());
        try {
            while (true) {
                requireOpen();
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    throw ScriptHostFailure.queueTimeout();
                }
                PooledWorker worker = idle.poll(remaining, TimeUnit.NANOSECONDS);
                if (worker == null) {
                    throw ScriptHostFailure.queueTimeout();
                }
                if (worker.closedMarker) {
                    idle.offer(CLOSED_MARKER);
                    requireOpen();
                }
                if (usable(worker)) {
                    return lease(worker);
                }
                discard(worker);
                requestSupply();
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Worker queue wait interrupted");
        } finally {
            waiterCount.decrementAndGet();
            waiterSlots.release();
        }
    }

    private PooledWorker takeUsableIdle() {
        PooledWorker worker;
        while ((worker = idle.poll()) != null) {
            if (worker.closedMarker) {
                idle.offer(CLOSED_MARKER);
                // requireOpen() 在池已关闭时必然抛出；continue 显式固化
                // "marker 永不落入 usable() 分支" 的不变量（marker 的 client 为 null）。
                requireOpen();
                continue;
            }
            if (usable(worker)) {
                return worker;
            }
            discard(worker);
        }
        return null;
    }

    private boolean usable(PooledWorker worker) {
        return worker.client.reusable()
                && elapsed(worker.createdAtMs) < config.workerMaxLifetimeMs();
    }

    private WorkerLease lease(PooledWorker worker) {
        return new WorkerLease(worker.client, () -> release(worker));
    }

    private void release(PooledWorker worker) {
        worker.executions++;
        if (closed.get()
                || !worker.client.reusable()
                || worker.executions >= config.workerMaxExecutions()
                || elapsed(worker.createdAtMs) >= config.workerMaxLifetimeMs()) {
            discard(worker);
            requestSupply();
            return;
        }
        if (!offerIdle(worker)) {
            return;
        }
        requestSupply();
    }

    private PooledWorker createWorker() {
        CreationReservation creation = reserveCreation();
        return creation == null ? null : startCreation(creation);
    }

    private CreationReservation reserveCreation() {
        synchronized (lifecycleLock) {
            if (closed.get()) {
                return null;
            }
            int current = workerCount.get();
            while (current < config.maxWorkersPerLanguage()) {
                if (workerCount.compareAndSet(current, current + 1)) {
                    CreationReservation creation = new CreationReservation();
                    creations.add(creation);
                    return creation;
                }
                current = workerCount.get();
            }
            return null;
        }
    }

    private CreationReservation reserveSupply() {
        synchronized (lifecycleLock) {
            int pending = creations.size();
            if (closed.get()
                    || (idle.size() + pending >= config.minIdlePerLanguage()
                    && pending >= waiterCount.get())) {
                return null;
            }
            return reserveCreation();
        }
    }

    private PooledWorker startCreation(CreationReservation creation) {
        WorkerClient client = null;
        try {
            if (!beginCreation(creation)) {
                return null;
            }
            String workerId = language + "-" + workerSequence.incrementAndGet();
            long createdAtMs = clock.millis();
            client = clientFactory.start(new WorkerLaunchSpec(workerId, language));
            PooledWorker worker = new PooledWorker(client, createdAtMs);
            synchronized (lifecycleLock) {
                if (closed.get() || !creation.active) {
                    cancelCreationLocked(creation);
                } else {
                    creation.active = false;
                    creations.remove(creation);
                    workers.add(worker);
                    return worker;
                }
            }
            client.close();
            return null;
        } catch (RuntimeException failure) {
            cancelCreation(creation);
            if (client != null) {
                client.close();
            }
            throw failure;
        } finally {
            finishCreation(creation);
        }
    }

    private boolean beginCreation(CreationReservation creation) {
        synchronized (lifecycleLock) {
            if (!creation.active) {
                return false;
            }
            creation.started = true;
            creation.owner = Thread.currentThread();
            return true;
        }
    }

    private void finishCreation(CreationReservation creation) {
        synchronized (lifecycleLock) {
            creation.owner = null;
        }
        creation.finished.countDown();
    }

    private void cancelCreation(CreationReservation creation) {
        synchronized (lifecycleLock) {
            cancelCreationLocked(creation);
        }
    }

    private void cancelCreationLocked(CreationReservation creation) {
        if (creation.active) {
            creation.active = false;
            creations.remove(creation);
            workerCount.decrementAndGet();
        }
        if (!creation.started) {
            creation.finished.countDown();
        }
    }

    private void supply(CreationReservation creation) {
        PooledWorker worker = startCreation(creation);
        if (worker != null) {
            offerIdle(worker);
        }
    }

    private boolean offerIdle(PooledWorker worker) {
        worker.idleSinceMs = clock.millis();
        if (!idle.offer(worker) || closed.get()) {
            discard(worker);
            return false;
        }
        return true;
    }

    private void discard(PooledWorker worker) {
        if (worker.closedMarker) {
            return;
        }
        idle.remove(worker);
        if (workers.remove(worker)) {
            workerCount.decrementAndGet();
            worker.client.close();
        }
    }

    private void ensureMinimumIdle() {
        while (!closed.get() && idle.size() < config.minIdlePerLanguage()) {
            PooledWorker worker = createWorker();
            if (worker == null) {
                return;
            }
            if (!offerIdle(worker)) {
                return;
            }
        }
    }

    private void ensureSupply() {
        while (!closed.get()
                && (idle.size() < config.minIdlePerLanguage() || waiterCount.get() > 0)) {
            PooledWorker worker = createWorker();
            if (worker == null) {
                return;
            }
            if (!offerIdle(worker)) {
                return;
            }
        }
    }

    private void requestSupply() {
        CreationReservation creation = reserveSupply();
        if (creation == null) {
            return;
        }
        try {
            maintenance.execute(() -> supply(creation));
        } catch (RejectedExecutionException ignored) {
            cancelCreation(creation);
            // Closing stops all replenishment.
        }
    }

    private void maintain() {
        if (closed.get()) {
            return;
        }
        // 快照保证每个空闲 Worker 仅检查一次；remove 成功才获得回收/归还所有权。
        // 最低空闲数只保护健康进程，不得阻止死亡或寿命到期进程的补建。
        for (PooledWorker worker : idle.toArray(PooledWorker[]::new)) {
            if (worker.closedMarker || !idle.remove(worker)) {
                continue;
            }
            if (!usable(worker)
                    || (idle.size() >= config.minIdlePerLanguage()
                    && elapsed(worker.idleSinceMs) >= config.workerIdleTimeoutMs())) {
                discard(worker);
            } else if (!idle.offer(worker) || closed.get()) {
                // 并发 release() 可能占满空闲队列：offer 失败的 worker 若不 discard，
                // 将既不在队列也无人持有，成为永不回收的孤儿进程（与 offerIdle 同纪律）。
                discard(worker);
            }
        }
        ensureSupply();
    }

    private long elapsed(long sinceMs) {
        return Math.max(0, clock.millis() - sinceMs);
    }

    private void requireOpen() {
        if (closed.get()) {
            throw new IllegalStateException("Worker pool is closed");
        }
    }

    private static final class PooledWorker {
        private final WorkerClient client;
        private final long createdAtMs;
        private final boolean closedMarker;
        private long idleSinceMs;
        private int executions;

        private PooledWorker(WorkerClient client, long createdAtMs) {
            this.client = client;
            this.createdAtMs = createdAtMs;
            this.closedMarker = false;
            this.idleSinceMs = createdAtMs;
        }

        private PooledWorker() {
            this.client = null;
            this.createdAtMs = 0;
            this.closedMarker = true;
        }

        private static PooledWorker closedMarker() {
            return new PooledWorker();
        }
    }

    private static final class CreationReservation {
        private boolean active = true;
        private boolean started;
        private Thread owner;
        private final CountDownLatch finished = new CountDownLatch(1);
    }
}
