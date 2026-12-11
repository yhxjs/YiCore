/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host.pool;

import com.yicore.script.host.config.WorkerPoolConfig;
import com.yicore.script.host.transport.WorkerClientFactory;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class WorkerPoolManagerTest {
    @Test
    void groovyAndJsPoolsAreIndependentAndPrewarmed() throws Exception {
        WorkerPoolConfig config = LanguageWorkerPoolTest.config(
                1, 1, 1, 100, 100, 600_000, 60_000);
        TestLauncher launcher = new TestLauncher();
        try (WorkerClientFactory factory = new WorkerClientFactory(launcher, config);
            WorkerPoolManager manager = new WorkerPoolManager(config, factory)) {
            assertEquals(2, launcher.launchCount());
            assertEquals(new WorkerPoolStats(1, 1, 0, 0), manager.stats("groovy"));
            assertEquals(new WorkerPoolStats(1, 1, 0, 0), manager.stats("js"));
            try (WorkerLease groovy = manager.acquire("groovy");
                 WorkerLease js = manager.acquire("js")) {
                assertNotSame(groovy.client(), js.client());
                assertEquals(new WorkerPoolStats(1, 0, 1, 0), manager.stats("groovy"));
                assertEquals(new WorkerPoolStats(1, 0, 1, 0), manager.stats("js"));
            }
            assertEquals(new WorkerPoolStats(1, 1, 0, 0), manager.stats("groovy"));
            assertThrows(IllegalArgumentException.class, () -> manager.acquire("ruby"));
            assertThrows(IllegalArgumentException.class, () -> manager.stats("ruby"));
        }
    }
}
