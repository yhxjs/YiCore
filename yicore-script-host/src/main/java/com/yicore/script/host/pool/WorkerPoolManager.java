/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host.pool;

import com.yicore.script.host.config.WorkerPoolConfig;
import com.yicore.script.host.transport.WorkerClientFactory;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

public final class WorkerPoolManager implements AutoCloseable {
    private final WorkerClientFactory clientFactory;
    private final LanguageWorkerPool groovy;
    private final LanguageWorkerPool javascript;
    private final AtomicBoolean closed = new AtomicBoolean();

    public WorkerPoolManager(WorkerPoolConfig config, WorkerClientFactory clientFactory) {
        Objects.requireNonNull(config, "config");
        this.clientFactory = Objects.requireNonNull(clientFactory, "clientFactory");
        LanguageWorkerPool groovyPool = null;
        try {
            groovyPool = new LanguageWorkerPool("groovy", config, clientFactory);
            this.groovy = groovyPool;
            this.javascript = new LanguageWorkerPool("js", config, clientFactory);
        } catch (RuntimeException failure) {
            if (groovyPool != null) {
                groovyPool.close();
            }
            clientFactory.close();
            throw failure;
        }
    }

    public WorkerLease acquire(String language) {
        if (closed.get()) {
            throw new IllegalStateException("Worker pool manager is closed");
        }
        return switch (Objects.requireNonNull(language, "language")) {
            case "groovy" -> groovy.acquire();
            case "js" -> javascript.acquire();
            default -> throw new IllegalArgumentException("unsupported worker language");
        };
    }

    public boolean isReady() {
        return !closed.get() && groovy.isReady() && javascript.isReady();
    }

    public WorkerPoolStats stats(String language) {
        return switch (Objects.requireNonNull(language, "language")) {
            case "groovy" -> groovy.stats();
            case "js" -> javascript.stats();
            default -> throw new IllegalArgumentException("unsupported worker language");
        };
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        groovy.close();
        javascript.close();
        clientFactory.close();
    }
}
