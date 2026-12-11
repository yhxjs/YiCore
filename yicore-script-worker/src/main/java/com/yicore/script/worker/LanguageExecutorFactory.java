/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.worker;

import com.yicore.script.worker.groovy.GroovyScriptExecutor;
import com.yicore.script.worker.javascript.GraalJsScriptExecutor;

import java.io.OutputStream;
import java.util.Objects;

public final class LanguageExecutorFactory {
    private LanguageExecutorFactory() {
    }

    public static LanguageExecutor create(String language, OutputStream diagnostics) {
        Objects.requireNonNull(language, "language");
        Objects.requireNonNull(diagnostics, "diagnostics");
        return switch (language) {
            case "groovy" -> new GroovyScriptExecutor(diagnostics);
            case "js" -> new GraalJsScriptExecutor(diagnostics);
            default -> throw new IllegalArgumentException("Unsupported script language");
        };
    }
}
