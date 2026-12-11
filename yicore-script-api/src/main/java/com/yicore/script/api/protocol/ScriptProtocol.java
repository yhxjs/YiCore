/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.api.protocol;

public final class ScriptProtocol {
    public static final int VERSION = 2;
    public static final String READY = "READY";
    public static final String EXECUTE = "EXECUTE";
    public static final String RESULT = "RESULT";
    public static final String VALIDATE = "VALIDATE";
    public static final String VALIDATION_RESULT = "VALIDATION_RESULT";

    private ScriptProtocol() {
    }

    static void requireType(String actual, String expected) {
        if (!expected.equals(actual)) {
            throw new IllegalArgumentException("type must be " + expected);
        }
    }

    static void requireVersion(int protocolVersion) {
        if (protocolVersion != VERSION) {
            throw new IllegalArgumentException("protocolVersion must be " + VERSION);
        }
    }

    static String requireNonBlank(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }

    static <T> T requireNonNull(T value, String name) {
        if (value == null) {
            throw new IllegalArgumentException(name + " must not be null");
        }
        return value;
    }

    static long requirePositive(long value, String name) {
        if (value <= 0) {
            throw new IllegalArgumentException(name + " must be greater than zero");
        }
        return value;
    }
}
