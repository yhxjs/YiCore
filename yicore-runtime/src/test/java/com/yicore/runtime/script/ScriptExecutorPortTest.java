/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.script;

import com.yicore.runtime.error.ErrorCodes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScriptExecutorPortTest {

    @Test
    void requestExposesExactFieldsAndOwnsPlainJsonInput() {
        List<Object> nested = new ArrayList<>(List.of("original"));
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("items", nested);

        ScriptExecutionRequest request = new ScriptExecutionRequest(
                "request-1",
                "execution-1",
                "node-1",
                "groovy",
                "calculate-price",
                "2.1.0",
                input,
                3_000,
                1_048_576
        );
        nested.set(0, "changed");
        input.put("late", true);

        assertEquals("request-1", request.requestId());
        assertEquals("execution-1", request.executionId());
        assertEquals("node-1", request.nodeId());
        assertEquals("groovy", request.language());
        assertEquals("calculate-price", request.scriptCode());
        assertEquals("2.1.0", request.version());
        assertEquals(Map.of("items", List.of("original")), request.input());
        assertEquals(3_000, request.timeoutMs());
        assertEquals(1_048_576, request.maxOutputBytes());
        assertThrows(UnsupportedOperationException.class, () -> request.input().put("x", true));
    }

    @Test
    void requestRejectsBlankInvalidLimitsAndUnsafeInput() {
        assertThrows(IllegalArgumentException.class,
                () -> request(" ", "execution", "node", "groovy", "script", "1", Map.of(), 1, 1));
        assertThrows(IllegalArgumentException.class,
                () -> request("request", "execution", "node", "groovy", "script", "1", Map.of(), 0, 1));
        assertThrows(IllegalArgumentException.class,
                () -> request("request", "execution", "node", "groovy", "script", "1", Map.of(), 1, 0));
        assertThrows(IllegalArgumentException.class,
                () -> request("request", "execution", "node", "groovy", "script", "1",
                        Map.of("unsafe", Instant.EPOCH), 1, 1));
        assertThrows(IllegalArgumentException.class,
                () -> request("request", "execution", "node", "groovy", "script", "1",
                        Map.of("unsafe", Double.NaN), 1, 1));
    }

    @Test
    void resultAndErrorOwnPlainJsonValuesAndEnforceConsistentState() {
        List<Object> outputItems = new ArrayList<>(List.of("original"));
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("items", outputItems);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("line", 12);

        ScriptExecutionResult success = new ScriptExecutionResult(true, output, null);
        ScriptExecutionError error = new ScriptExecutionError(
                ErrorCodes.SCRIPT_RUNTIME,
                "Script execution failed",
                true,
                details
        );
        ScriptExecutionResult failed = new ScriptExecutionResult(false, null, error);
        outputItems.set(0, "changed");
        details.put("late", true);

        assertTrue(success.success());
        assertEquals(Map.of("items", List.of("original")), success.output());
        assertNull(success.error());
        assertFalse(failed.success());
        assertNull(failed.output());
        assertEquals(error, failed.error());
        assertEquals(Map.of("line", 12), failed.error().details());
        assertThrows(UnsupportedOperationException.class,
                () -> ((Map<String, Object>) success.output()).put("x", true));
        assertThrows(UnsupportedOperationException.class, () -> failed.error().details().put("x", true));
        assertThrows(IllegalArgumentException.class,
                () -> new ScriptExecutionResult(true, Map.of(), error));
        assertThrows(IllegalArgumentException.class,
                () -> new ScriptExecutionResult(false, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> new ScriptExecutionResult(false, Map.of("unexpected", true), error));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            ErrorCodes.SCRIPT_QUEUE_TIMEOUT,
            ErrorCodes.SCRIPT_WORKER_START,
            ErrorCodes.SCRIPT_PROTOCOL,
            ErrorCodes.SCRIPT_COMPILE,
            ErrorCodes.SCRIPT_RUNTIME,
            ErrorCodes.SCRIPT_TIMEOUT,
            ErrorCodes.SCRIPT_OUTPUT_LIMIT,
            ErrorCodes.SCRIPT_WORKER_EXIT
    })
    void scriptErrorAcceptsEveryStableScriptCode(String code) {
        ScriptExecutionError error = new ScriptExecutionError(code, "failed", false, Map.of());

        assertEquals(code, error.code());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {
            "",
            " ",
            "YC-SCRIPT-",
            "YC-SCRIPT-NOT-A-DEFINED-CODE",
            "YC-SCRIPT-java.lang.IllegalStateException",
            "YC-RUNTIME-INTERNAL"
    })
    void scriptErrorRejectsAnythingOutsideStableAllowlist(String code) {
        assertThrows(IllegalArgumentException.class,
                () -> new ScriptExecutionError(code, "failed", false, Map.of()));
    }

    @Test
    void scriptErrorRejectsUnsafeDetails() {
        assertThrows(IllegalArgumentException.class,
                () -> new ScriptExecutionError(ErrorCodes.SCRIPT_PROTOCOL, "failed", false,
                        Map.of("unsafe", new LinkedHashSet<>(List.of("x")))));
        assertThrows(IllegalArgumentException.class,
                () -> new ScriptExecutionError(ErrorCodes.SCRIPT_PROTOCOL, "failed", false,
                        Map.of("unsafe", UUID.randomUUID())));
    }

    @Test
    void fakeExecutorCanBeAPlainLambda() {
        ScriptExecutorPort fake = request -> new ScriptExecutionResult(
                true,
                Map.of("script", request.scriptCode(), "input", request.input()),
                null
        );

        ScriptExecutionResult result = fake.execute(request(
                "request", "execution", "node", "javascript", "echo", "1.0.0",
                Map.of("value", 7), 100, 1_024
        ));

        assertEquals(Map.of("script", "echo", "input", Map.of("value", 7)), result.output());
    }

    private static ScriptExecutionRequest request(
            String requestId,
            String executionId,
            String nodeId,
            String language,
            String scriptCode,
            String version,
            Map<String, Object> input,
            long timeoutMs,
            long maxOutputBytes
    ) {
        return new ScriptExecutionRequest(
                requestId,
                executionId,
                nodeId,
                language,
                scriptCode,
                version,
                input,
                timeoutMs,
                maxOutputBytes
        );
    }
}
