/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.compile;

import java.util.List;

public class CompileException extends RuntimeException {
    private final String code;
    private final CompileReport report;

    public CompileException(String code, String message) {
        this(code, message, null);
    }

    public CompileException(String code, String message, Throwable cause) {
        this(code, message, cause, CompileReport.error(code, message));
    }

    public CompileException(String code, String message, Throwable cause, CompileReport report) {
        super(message, cause);
        this.code = code;
        this.report = report;
    }

    public CompileException(CompileReport report) {
        this(primary(report).code(), primary(report).message(), null, report);
    }

    public String code() {
        return code;
    }

    public CompileReport report() {
        return report;
    }

    private static CompileReport.Diagnostic primary(CompileReport report) {
        List<CompileReport.Diagnostic> errors = report == null ? List.of() : report.errors();
        if (errors.isEmpty()) {
            throw new IllegalArgumentException("report must contain an error");
        }
        return errors.getFirst();
    }
}
