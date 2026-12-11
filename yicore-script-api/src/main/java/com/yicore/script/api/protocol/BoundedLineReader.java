/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.api.protocol;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/** Reads UTF-8 lines without allocating beyond the configured line limit. */
public final class BoundedLineReader {
    private final InputStream input;
    private final int maxBytes;

    public BoundedLineReader(InputStream input, int maxBytes) {
        this.input = Objects.requireNonNull(input, "input");
        if (maxBytes <= 0) {
            throw new IllegalArgumentException("maxBytes must be greater than zero");
        }
        this.maxBytes = maxBytes;
    }

    public String readLine() throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream(Math.min(maxBytes, 8192));
        boolean sawByte = false;
        boolean pendingCarriageReturn = false;
        while (true) {
            int current = input.read();
            if (current == -1) {
                if (pendingCarriageReturn) {
                    append(line, '\r');
                }
                return sawByte ? decode(line) : null;
            }
            sawByte = true;
            if (current == '\n') {
                return decode(line);
            }
            if (pendingCarriageReturn) {
                append(line, '\r');
                pendingCarriageReturn = false;
            }
            if (current == '\r') {
                pendingCarriageReturn = true;
            } else {
                append(line, current);
            }
        }
    }

    private void append(ByteArrayOutputStream line, int value) throws ProtocolException {
        if (line.size() >= maxBytes) {
            throw new ProtocolException("Protocol line exceeds maximum byte length of " + maxBytes);
        }
        line.write(value);
    }

    private String decode(ByteArrayOutputStream line) throws ProtocolException {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(line.toByteArray()))
                    .toString();
        } catch (CharacterCodingException exception) {
            throw new ProtocolException("Protocol line is not valid UTF-8", exception);
        }
    }
}
