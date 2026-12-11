/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host.transport;

import org.junit.jupiter.api.Test;

import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.awaitility.Awaitility.await;

class StderrDrainerTest {
    @Test
    void drainsWithoutRetainingMoreThanTheConfiguredLimit() throws Exception {
        PipedInputStream input = new PipedInputStream();
        PipedOutputStream output = new PipedOutputStream(input);
        StderrDrainer drainer = new StderrDrainer(input, 8);

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var draining = executor.submit(drainer::drain);
            output.write("0123456789abcdef".getBytes(StandardCharsets.UTF_8));
            output.close();
            draining.get(1, TimeUnit.SECONDS);
        }

        assertArrayEquals("01234567".getBytes(StandardCharsets.UTF_8), drainer.snapshot());
        assertTrue(drainer.truncated());
    }

    @Test
    void resetCreatesAnIndependentPerRequestCapture() throws Exception {
        PipedInputStream input = new PipedInputStream();
        PipedOutputStream output = new PipedOutputStream(input);
        StderrDrainer drainer = new StderrDrainer(input, 16);

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var draining = executor.submit(drainer::drain);
            try (output) {
                output.write("first".getBytes(StandardCharsets.UTF_8));
                output.flush();
                assertTrue(awaitSnapshot(drainer, "first", 1_000));
                drainer.reset();
                output.write("next".getBytes(StandardCharsets.UTF_8));
            }
            draining.get(1, TimeUnit.SECONDS);
        }

        assertArrayEquals("next".getBytes(StandardCharsets.UTF_8), drainer.snapshot());
        assertFalse(drainer.truncated());
    }

    private static boolean awaitSnapshot(StderrDrainer drainer, String expected, long timeoutMs) {
        byte[] bytes = expected.getBytes(StandardCharsets.UTF_8);
        // Awaitility 有界轮询替代手工 deadline + Thread.sleep(1) 循环；
        // until 超时抛 ConditionTimeoutError，走到返回即快照已匹配。
        await()
                .atMost(timeoutMs, TimeUnit.MILLISECONDS)
                .pollDelay(java.time.Duration.ofMillis(1))
                .until(() -> java.util.Arrays.equals(bytes, drainer.snapshot()));
        return true;
    }
}
