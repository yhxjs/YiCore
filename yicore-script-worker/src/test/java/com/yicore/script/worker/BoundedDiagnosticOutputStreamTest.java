/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.worker;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class BoundedDiagnosticOutputStreamTest {
    @Test
    void requiresAPositiveByteLimit() {
        assertThrows(IllegalArgumentException.class,
                () -> new BoundedDiagnosticOutputStream(OutputStream.nullOutputStream(), 0));
        assertThrows(IllegalArgumentException.class,
                () -> new BoundedDiagnosticOutputStream(OutputStream.nullOutputStream(), -1));
    }

    @Test
    void preservesAtMostTheConfiguredNumberOfBytes() throws Exception {
        ByteArrayOutputStream target = new ByteArrayOutputStream();
        BoundedDiagnosticOutputStream output = new BoundedDiagnosticOutputStream(target, 5);

        output.write(new byte[]{1, 2});
        output.write(new byte[]{3, 4, 5}, 0, 3);

        assertArrayEquals(new byte[]{1, 2, 3, 4, 5}, target.toByteArray());
    }

    @Test
    void silentlyTruncatesBulkAndSingleByteWritesAfterTheLimit() throws Exception {
        ByteArrayOutputStream target = new ByteArrayOutputStream();
        BoundedDiagnosticOutputStream output = new BoundedDiagnosticOutputStream(target, 4);

        output.write("\u4f60\u597d".getBytes(StandardCharsets.UTF_8));
        output.write('!');

        assertEquals(4, target.size());
        byte[] utf8 = "\u4f60\u597d".getBytes(StandardCharsets.UTF_8);
        assertArrayEquals(new byte[]{utf8[0], utf8[1], utf8[2], utf8[3]}, target.toByteArray());
    }

    @Test
    void flushesButDoesNotCloseTheUnderlyingStream() throws Exception {
        TrackingOutputStream target = new TrackingOutputStream();
        BoundedDiagnosticOutputStream output = new BoundedDiagnosticOutputStream(target, 8);

        output.write('a');
        output.flush();
        output.close();
        output.write('b');

        assertEquals(1, target.flushes);
        assertEquals(0, target.closes);
        assertEquals("ab", target.bytes.toString(StandardCharsets.UTF_8));
    }

    @Test
    void conservativelyConsumesBudgetWhenDelegatePartiallyWritesThenFails() throws Exception {
        PartiallyFailingOutputStream target = new PartiallyFailingOutputStream();
        BoundedDiagnosticOutputStream output = new BoundedDiagnosticOutputStream(target, 5);
        byte[] bytes = {1, 2, 3, 4, 5};

        assertThrows(IOException.class, () -> output.write(bytes));
        output.write(bytes);

        assertArrayEquals(new byte[]{1, 2}, target.bytes.toByteArray());
    }

    private static final class TrackingOutputStream extends OutputStream {
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private int flushes;
        private int closes;

        @Override
        public void write(int value) {
            bytes.write(value);
        }

        @Override
        public void flush() {
            flushes++;
        }

        @Override
        public void close() throws IOException {
            closes++;
        }
    }

    private static final class PartiallyFailingOutputStream extends OutputStream {
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private boolean failNextBulkWrite = true;

        @Override
        public void write(int value) {
            bytes.write(value);
        }

        @Override
        public void write(byte[] source, int offset, int length) throws IOException {
            if (failNextBulkWrite) {
                failNextBulkWrite = false;
                bytes.write(source, offset, 2);
                throw new IOException("partial write");
            }
            bytes.write(source, offset, length);
        }
    }
}
