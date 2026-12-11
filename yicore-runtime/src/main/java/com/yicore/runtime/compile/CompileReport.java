/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.compile;

import java.util.List;

public record CompileReport(
        List<Diagnostic> errors,
        List<Diagnostic> warnings
) {
    public CompileReport {
        errors = errors == null ? List.of() : List.copyOf(errors);
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
    }

    public static CompileReport error(String code, String message) {
        return new CompileReport(List.of(new Diagnostic(code, message, null)), List.of());
    }

    public boolean hasErrors() {
        return !errors.isEmpty();
    }

    public boolean hasWarnings() {
        return !warnings.isEmpty();
    }

    public record Diagnostic(String code, String message, String nodeId) {
    }
}
