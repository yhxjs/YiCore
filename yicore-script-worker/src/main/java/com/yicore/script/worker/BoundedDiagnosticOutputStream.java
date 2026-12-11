/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.worker;

import java.io.IOException;
import java.io.OutputStream;
import java.util.Objects;

public final class BoundedDiagnosticOutputStream extends OutputStream {
    private final OutputStream delegate;
    private final int maxBytes;
    private int remaining;

    public BoundedDiagnosticOutputStream(OutputStream delegate, int maxBytes) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        if (maxBytes <= 0) {
            throw new IllegalArgumentException("maxBytes must be greater than zero");
        }
        this.maxBytes = maxBytes;
        this.remaining = maxBytes;
    }

    void resetForRequest() {
        remaining = maxBytes;
    }

    @Override
    public void write(int value) throws IOException {
        if (remaining == 0) {
            return;
        }
        remaining--;
        delegate.write(value);
    }

    @Override
    public void write(byte[] bytes, int offset, int length) throws IOException {
        Objects.requireNonNull(bytes, "bytes");
        Objects.checkFromIndexSize(offset, length, bytes.length);
        int writable = Math.min(length, remaining);
        if (writable == 0) {
            return;
        }
        remaining -= writable;
        delegate.write(bytes, offset, writable);
    }

    @Override
    public void flush() throws IOException {
        delegate.flush();
    }

    @Override
    public void close() {
        // The diagnostic sink is owned by the worker process, not this bounded view.
    }
}
