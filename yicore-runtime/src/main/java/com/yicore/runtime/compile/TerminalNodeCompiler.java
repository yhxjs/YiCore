/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.compile;

import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.ir.NodeDefinition;
import com.yicore.runtime.ir.ScriptReference;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

final class TerminalNodeCompiler {
    private static final String DEFAULT_HALT_STATUS = "SUCCESS";
    private static final Set<String> HALT_STATUSES = Set.of("SUCCESS", "FAILURE");

    private final CompiledNodeFactory nodeFactory;

    TerminalNodeCompiler(CompiledNodeFactory nodeFactory) {
        this.nodeFactory = nodeFactory;
    }

    CompiledNode compileBreak(NodeDefinition source, String loopTargetId) {
        require(loopTargetId != null, ErrorCodes.COMPILE_SCHEMA,
                "BREAK is only valid inside a loop", source.id());
        return nodeFactory.withBreakTarget(nodeFactory.createLeaf(source, null, null), loopTargetId);
    }

    CompiledNode compileScript(NodeDefinition source) {
        requireText(source.language(), ErrorCodes.COMPILE_SCHEMA,
                "SCRIPT requires language", source.id());
        ScriptReference reference = source.scriptRef();
        require(reference != null, ErrorCodes.COMPILE_SCHEMA,
                "SCRIPT requires scriptRef", source.id());
        requireText(reference.scriptCode(), ErrorCodes.COMPILE_SCHEMA,
                "SCRIPT requires script code", source.id());
        requireText(reference.version(), ErrorCodes.COMPILE_SCHEMA,
                "SCRIPT requires fixed version", source.id());
        requireText(reference.functionLibraryVersion(), ErrorCodes.COMPILE_SCHEMA,
                "SCRIPT requires fixed function library version", source.id());
        require("none".equals(reference.functionLibraryVersion()), ErrorCodes.COMPILE_SCHEMA,
                "SCRIPT function library version must be 'none'", source.id());
        return nodeFactory.createLeaf(source, null, null);
    }

    CompiledNode compileHalt(NodeDefinition source) {
        String status = source.haltStatus() == null
                ? DEFAULT_HALT_STATUS
                : source.haltStatus().trim().toUpperCase(Locale.ROOT);
        require(HALT_STATUSES.contains(status), ErrorCodes.COMPILE_SCHEMA,
                "HALT status must be SUCCESS or FAILURE", source.id());
        return nodeFactory.createNode(
                source.id(), source.type(), List.of(), null, null, null, null, Map.of(), null,
                null, null, List.of(), null, null, null, source.config(), source.resilience(),
                null, null, null, null, null, null, null, null, null,
                source.inputMap(), source.outputMap(), status, sanitizeHaltMessage(source.haltMessage()),
                null, null, source.extensions()
        );
    }

    private static String requireText(String value, String code, String message, String nodeId) {
        require(value != null && !value.isBlank(), code, message, nodeId);
        return value.trim();
    }

    private static String sanitizeHaltMessage(String message) {
        if (message == null) {
            return null;
        }
        StringBuilder sanitized = new StringBuilder(Math.min(message.length(), 512));
        boolean pendingSpace = false;
        for (int index = 0; index < message.length() && sanitized.length() < 512; index++) {
            char value = message.charAt(index);
            if (Character.isISOControl(value) || Character.isWhitespace(value)) {
                pendingSpace = sanitized.length() > 0;
            } else {
                if (pendingSpace && sanitized.length() < 512) {
                    sanitized.append(' ');
                }
                sanitized.append(value);
                pendingSpace = false;
            }
        }
        return sanitized.isEmpty() ? null : sanitized.toString();
    }

    private static void require(boolean condition, String code, String message, String nodeId) {
        if (!condition) {
            throw failure(code, message, nodeId);
        }
    }

    private static CompileException failure(String code, String message, String nodeId) {
        CompileReport report = new CompileReport(
                List.of(new CompileReport.Diagnostic(code, message, nodeId)), List.of()
        );
        return new CompileException(report);
    }
}
