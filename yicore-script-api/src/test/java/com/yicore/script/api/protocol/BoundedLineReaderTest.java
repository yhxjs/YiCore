/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.api.protocol;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class BoundedLineReaderTest {
    @Test
    void returnsNullAtCleanEof() throws Exception {
        BoundedLineReader reader = reader("", 8);

        assertNull(reader.readLine());
    }

    @Test
    void returnsFinalUnterminatedLineThenEof() throws Exception {
        BoundedLineReader reader = reader("ready", 5);

        assertEquals("ready", reader.readLine());
        assertNull(reader.readLine());
    }

    @Test
    void handlesLfCrLfAndEmptyLines() throws Exception {
        BoundedLineReader reader = reader("first\nsecond\r\n\n\r\n", 8);

        assertEquals("first", reader.readLine());
        assertEquals("second", reader.readLine());
        assertEquals("", reader.readLine());
        assertEquals("", reader.readLine());
        assertNull(reader.readLine());
    }

    @Test
    void preservesBareCarriageReturnAsContent() throws Exception {
        BoundedLineReader reader = reader("a\rb\n", 3);

        assertEquals("a\rb", reader.readLine());
    }

    @Test
    void acceptsExactlyMaxBytes() throws Exception {
        BoundedLineReader reader = reader("1234\r\n", 4);

        assertEquals("1234", reader.readLine());
    }

    @Test
    void failsImmediatelyOnFirstByteBeyondLimit() {
        TrackingInputStream input = new TrackingInputStream("12345-never-read\n".getBytes(StandardCharsets.UTF_8));
        BoundedLineReader reader = new BoundedLineReader(input, 4);

        assertThrows(ProtocolException.class, reader::readLine);
        assertEquals(5, input.bytesRead());
    }

    @Test
    void rejectsInvalidBoundsAndMalformedUtf8() {
        assertThrows(IllegalArgumentException.class,
                () -> new BoundedLineReader(new ByteArrayInputStream(new byte[0]), 0));
        BoundedLineReader reader = new BoundedLineReader(
                new ByteArrayInputStream(new byte[]{(byte) 0xC3, (byte) 0x28, '\n'}), 8
        );
        assertThrows(ProtocolException.class, reader::readLine);
    }

    private static BoundedLineReader reader(String value, int maxBytes) {
        return new BoundedLineReader(
                new ByteArrayInputStream(value.getBytes(StandardCharsets.UTF_8)),
                maxBytes
        );
    }

    private static final class TrackingInputStream extends InputStream {
        private final byte[] bytes;
        private int index;

        private TrackingInputStream(byte[] bytes) {
            this.bytes = bytes;
        }

        @Override
        public int read() throws IOException {
            if (index == bytes.length) {
                return -1;
            }
            return bytes[index++] & 0xff;
        }

        private int bytesRead() {
            return index;
        }
    }
}
