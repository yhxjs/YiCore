/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host.transport;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;

final class StderrDrainer implements AutoCloseable {
    private static final int BUFFER_SIZE = 8_192;

    private final InputStream input;
    private final int maxBytes;
    private final ByteArrayOutputStream captured;
    private boolean truncated;

    StderrDrainer(InputStream input, int maxBytes) {
        this.input = Objects.requireNonNull(input, "input");
        if (maxBytes <= 0) {
            throw new IllegalArgumentException("maxBytes must be greater than zero");
        }
        this.maxBytes = maxBytes;
        this.captured = new ByteArrayOutputStream(Math.min(maxBytes, BUFFER_SIZE));
    }

    void drain() {
        byte[] buffer = new byte[BUFFER_SIZE];
        try {
            int count;
            while ((count = input.read(buffer)) != -1) {
                capture(buffer, count);
            }
        } catch (IOException ignored) {
            // Closing a worker stream is the normal way to stop the drainer.
        }
    }

    synchronized void reset() {
        captured.reset();
        truncated = false;
    }

    synchronized byte[] snapshot() {
        return captured.toByteArray();
    }

    synchronized boolean truncated() {
        return truncated;
    }

    @Override
    public void close() {
        try {
            input.close();
        } catch (IOException ignored) {
            // Cleanup must not replace the request terminal state.
        }
    }

    private synchronized void capture(byte[] bytes, int count) {
        int remaining = maxBytes - captured.size();
        int retained = Math.min(remaining, count);
        if (retained > 0) {
            captured.write(bytes, 0, retained);
        }
        if (retained < count) {
            truncated = true;
        }
    }
}
