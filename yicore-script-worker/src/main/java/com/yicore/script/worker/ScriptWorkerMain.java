/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.worker;

import com.yicore.script.api.protocol.ProtocolCodec;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

public final class ScriptWorkerMain {
    private static final int MAX_DIAGNOSTIC_BYTES = 64 * 1024;

    private ScriptWorkerMain() {
    }

    public static void main(String[] args) {
        int exit = run(args, System.in, System.out, System.err);
        if (exit != 0) {
            System.exit(exit);
        }
    }

    public static int run(String[] args, InputStream stdin, OutputStream stdout, OutputStream stderr) {
        String language = parseLanguage(args);
        if (language == null) {
            writeDiagnostic(stderr, "Invalid worker arguments\n");
            return 2;
        }
        BoundedDiagnosticOutputStream diagnostics = new BoundedDiagnosticOutputStream(
                stderr,
                MAX_DIAGNOSTIC_BYTES
        );
        LanguageExecutor executor;
        try {
            executor = LanguageExecutorFactory.create(language, diagnostics);
        } catch (RuntimeException exception) {
            writeDiagnostic(stderr, "Unable to create worker executor\n");
            return 2;
        }
        return new WorkerRuntime(
                language,
                "worker-" + ProcessHandle.current().pid(),
                executor,
                new ProtocolCodec(),
                diagnostics
        ).run(stdin, stdout);
    }

    private static String parseLanguage(String[] args) {
        if (args == null || args.length != 1 || args[0] == null) {
            return null;
        }
        return switch (args[0]) {
            case "--language=groovy" -> "groovy";
            case "--language=js" -> "js";
            default -> null;
        };
    }

    private static void writeDiagnostic(OutputStream stderr, String message) {
        try {
            stderr.write(message.getBytes(StandardCharsets.UTF_8));
            stderr.flush();
        } catch (IOException ignored) {
            // The process is already failing to start.
        }
    }
}
