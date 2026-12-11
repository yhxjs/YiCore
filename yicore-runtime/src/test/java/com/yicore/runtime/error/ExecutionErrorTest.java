/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.error;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExecutionErrorTest {

    @Test
    void preservesAllStableErrorCodeStrings() {
        assertEquals("YC-COMPILE-SCHEMA", ErrorCodes.COMPILE_SCHEMA);
        assertEquals("YC-COMPILE-REFERENCE", ErrorCodes.COMPILE_REFERENCE);
        assertEquals("YC-COMPILE-CYCLE", ErrorCodes.COMPILE_CYCLE);
        assertEquals("YC-COMPILE-WRITE-CONFLICT", ErrorCodes.COMPILE_WRITE_CONFLICT);
        assertEquals("YC-RUNTIME-TIMEOUT", ErrorCodes.RUNTIME_TIMEOUT);
        assertEquals("YC-RUNTIME-CANCELLED", ErrorCodes.RUNTIME_CANCELLED);
        assertEquals("YC-RUNTIME-LOOP-LIMIT", ErrorCodes.RUNTIME_LOOP_LIMIT);
        assertEquals("YC-RUNTIME-NODE-LIMIT", ErrorCodes.RUNTIME_NODE_LIMIT);
        assertEquals("YC-RUNTIME-CONTEXT-LIMIT", ErrorCodes.RUNTIME_CONTEXT_LIMIT);
        assertEquals("YC-RUNTIME-WRITE-CONFLICT", ErrorCodes.RUNTIME_WRITE_CONFLICT);
        assertEquals("YC-RUNTIME-DEPTH-LIMIT", ErrorCodes.RUNTIME_DEPTH_LIMIT);
        assertEquals("YC-RUNTIME-INTERNAL", ErrorCodes.RUNTIME_INTERNAL);
        assertEquals("YC-RUNTIME-CONDITION", ErrorCodes.RUNTIME_CONDITION);
        assertEquals("YC-RUNTIME-HALTED", ErrorCodes.RUNTIME_HALTED);
        assertEquals("YC-COMPONENT-NOT-FOUND", ErrorCodes.COMPONENT_NOT_FOUND);
        assertEquals("YC-COMPONENT-FAILED", ErrorCodes.COMPONENT_FAILED);
        assertEquals("YC-COMPONENT-ACTION-FAILED", ErrorCodes.COMPONENT_ACTION_FAILED);
        assertEquals("YC-COMPILE-COMPONENT-DUPLICATE", ErrorCodes.COMPILE_COMPONENT_DUPLICATE);
        assertEquals("YC-SCRIPT-QUEUE-TIMEOUT", ErrorCodes.SCRIPT_QUEUE_TIMEOUT);
        assertEquals("YC-SCRIPT-WORKER-START", ErrorCodes.SCRIPT_WORKER_START);
        assertEquals("YC-SCRIPT-PROTOCOL", ErrorCodes.SCRIPT_PROTOCOL);
        assertEquals("YC-SCRIPT-COMPILE", ErrorCodes.SCRIPT_COMPILE);
        assertEquals("YC-SCRIPT-RUNTIME", ErrorCodes.SCRIPT_RUNTIME);
        assertEquals("YC-SCRIPT-TIMEOUT", ErrorCodes.SCRIPT_TIMEOUT);
        assertEquals("YC-SCRIPT-OUTPUT-LIMIT", ErrorCodes.SCRIPT_OUTPUT_LIMIT);
        assertEquals("YC-SCRIPT-WORKER-EXIT", ErrorCodes.SCRIPT_WORKER_EXIT);
    }

    @Test
    void runtimeFailureRetainsCauseButSerializesOnlyStableExecutionError() throws Exception {
        IllegalStateException internal = new IllegalStateException("implementation detail");
        ExecutionError stable = new ExecutionError(
                ErrorCodes.COMPONENT_FAILED,
                "Component execution failed",
                "node-1",
                "payment",
                ErrorCategory.COMPONENT,
                true,
                Map.of("attempt", 2),
                List.of()
        );

        RuntimeFailure failure = new RuntimeFailure(stable, internal);
        String json = new ObjectMapper().writeValueAsString(failure.error());

        assertEquals(stable, failure.error());
        assertEquals(stable.code(), failure.code());
        assertEquals(internal, failure.getCause());
        assertTrue(json.contains("YC-COMPONENT-FAILED"));
        assertFalse(json.contains("IllegalStateException"));
        assertFalse(json.contains("implementation detail"));
        assertFalse(json.contains("stackTrace"));
        assertFalse(json.contains("cause"));
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @MethodSource("errorCodeCategories")
    void stringCodeConstructorsMapEveryStableCodeToItsCategory(String code, ErrorCategory category) {
        assertEquals(category, new RuntimeFailure(code, "message").error().category());
        var cause = new IllegalStateException();
        var failure = new RuntimeFailure(code, "message", cause);
        assertEquals(code, failure.code());
        assertEquals("message", failure.getMessage());
        assertEquals(category, failure.error().category());
        assertEquals(cause, failure.getCause());
    }

    @Test
    void executionErrorOwnsImmutableRecursiveCopies() {
        List<Object> nested = new ArrayList<>();
        nested.add("original");
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("nested", nested);
        List<ExecutionError> suppressed = new ArrayList<>();

        ExecutionError error = new ExecutionError(
                ErrorCodes.RUNTIME_INTERNAL,
                "Stable message",
                null,
                null,
                ErrorCategory.INTERNAL,
                false,
                details,
                suppressed
        );
        nested.set(0, "changed");
        suppressed.add(error);

        assertEquals(List.of("original"), error.details().get("nested"));
        assertTrue(error.suppressedErrors().isEmpty());
        assertThrows(UnsupportedOperationException.class,
                () -> ((List<Object>) error.details().get("nested")).add("x"));
        assertThrows(UnsupportedOperationException.class,
                () -> error.details().put("x", true));
        assertThrows(UnsupportedOperationException.class,
                () -> error.suppressedErrors().add(error));
    }
    @Test
    void rejectsDirectAndNestedNonJsonDetailValues() {
        List<Object> unsupported = List.of(
                new IllegalStateException("implementation detail"),
                IllegalStateException.class,
                new LinkedHashSet<>(List.of("value")),
                Instant.EPOCH,
                UUID.randomUUID(),
                new Object()
        );

        unsupported.forEach(value -> {
            assertThrows(IllegalArgumentException.class, () -> errorWithDetails(Map.of("value", value)));
            assertThrows(IllegalArgumentException.class,
                    () -> errorWithDetails(Map.of("nested", List.of(Map.of("value", value)))));
        });
    }

    @Test
    void convertsArraysToOwnedImmutableListsAndRejectsUnsafeNumbers() {
        String[] aliases = {"original"};
        ExecutionError error = errorWithDetails(Map.of("array", aliases));
        aliases[0] = "changed";

        assertEquals(List.of("original"), error.details().get("array"));
        assertThrows(UnsupportedOperationException.class,
                () -> ((List<Object>) error.details().get("array")).add("x"));
        assertThrows(IllegalArgumentException.class,
                () -> errorWithDetails(Map.of("number", Double.NaN)));
        assertThrows(IllegalArgumentException.class,
                () -> errorWithDetails(Map.of("number", Float.POSITIVE_INFINITY)));
    }

    @Test
    void executionErrorRejectsContainerCyclesWithControlledSanitizedErrors() {
        List<Object> selfList = new ArrayList<>();
        selfList.add(selfList);

        Map<String, Object> selfMap = new LinkedHashMap<>();
        selfMap.put("self", selfMap);

        Map<String, Object> mutualMap = new LinkedHashMap<>();
        List<Object> mutualList = new ArrayList<>();
        mutualMap.put("list", mutualList);
        mutualList.add(mutualMap);

        Object[] selfArray = new Object[1];
        selfArray[0] = selfArray;

        assertControlledDetailsRejection(Map.of("value", selfList),
                "Plain JSON value contains a cyclic container reference");
        assertControlledDetailsRejection(selfMap,
                "Plain JSON value contains a cyclic container reference");
        assertControlledDetailsRejection(Map.of("value", mutualMap),
                "Plain JSON value contains a cyclic container reference");
        assertControlledDetailsRejection(Map.of("value", selfArray),
                "Plain JSON value contains a cyclic container reference");
    }

    @Test
    void executionErrorAcceptsSharedAliasesAndOwnsBothCopies() {
        Map<String, Object> shared = new LinkedHashMap<>();
        shared.put("name", "original");

        ExecutionError error = errorWithDetails(Map.of("left", shared, "right", shared));
        shared.put("name", "changed");

        assertEquals(Map.of("name", "original"), error.details().get("left"));
        assertEquals(Map.of("name", "original"), error.details().get("right"));
        assertThrows(UnsupportedOperationException.class,
                () -> ((Map<String, Object>) error.details().get("left")).put("extra", true));
    }

    @Test
    void executionErrorEnforcesPlainJsonDepthBoundary() {
        errorWithDetails(Map.of("child", nestedMaps(127)));

        assertControlledDetailsRejection(
                Map.of("child", nestedMaps(128)),
                "Plain JSON value exceeds maximum nesting depth of 128"
        );
    }

    @Test
    void unsafeDetailsCannotSerializeJavaImplementationInformation() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        List<Object> unsafeValues = List.of(
                new IllegalStateException("implementation detail"),
                IllegalStateException.class,
                Set.of("value")
        );

        for (Object value : unsafeValues) {
            assertThrows(IllegalArgumentException.class, () -> errorWithDetails(Map.of("value", value)));
        }
        String json = mapper.writeValueAsString(errorWithDetails(Map.of(
                "nested", List.of(Map.of("safe", "value"))
        )));
        assertFalse(json.contains("stackTrace"));
        assertFalse(json.contains("implementation detail"));
        assertFalse(json.contains("java.lang"));
    }

    private static Stream<Arguments> errorCodeCategories() throws IllegalAccessException {
        Map<String, ErrorCategory> categories = Map.ofEntries(
                Map.entry(ErrorCodes.RUNTIME_TIMEOUT, ErrorCategory.TIMEOUT),
                Map.entry(ErrorCodes.RUNTIME_CANCELLED, ErrorCategory.CANCELLED),
                Map.entry(ErrorCodes.RUNTIME_LOOP_LIMIT, ErrorCategory.LIMIT),
                Map.entry(ErrorCodes.RUNTIME_NODE_LIMIT, ErrorCategory.LIMIT),
                Map.entry(ErrorCodes.RUNTIME_CONTEXT_LIMIT, ErrorCategory.LIMIT),
                Map.entry(ErrorCodes.RUNTIME_DEPTH_LIMIT, ErrorCategory.LIMIT),
                Map.entry(ErrorCodes.RUNTIME_CONDITION, ErrorCategory.CONDITION),
                Map.entry(ErrorCodes.RUNTIME_INTERNAL, ErrorCategory.INTERNAL)
        );
        List<Arguments> arguments = new ArrayList<>();
        for (Field field : ErrorCodes.class.getDeclaredFields()) {
            if (Modifier.isPublic(field.getModifiers())
                    && Modifier.isStatic(field.getModifiers())
                    && field.getType() == String.class) {
                String code = (String) field.get(null);
                ErrorCategory category = categories.getOrDefault(code, prefixCategory(code));
                arguments.add(Arguments.of(code, category));
            }
        }
        return arguments.stream();
    }

    private static ErrorCategory prefixCategory(String code) {
        if (code.startsWith("YC-COMPILE-")) {
            return ErrorCategory.COMPILE;
        }
        if (code.startsWith("YC-COMPONENT-")) {
            return ErrorCategory.COMPONENT;
        }
        if (code.startsWith("YC-SCRIPT-")) {
            return ErrorCategory.SCRIPT;
        }
        return ErrorCategory.RUNTIME;
    }

    private static Object nestedMaps(int depth) {
        Object value = "leaf";
        for (int level = 0; level < depth; level++) {
            value = Map.of("child", value);
        }
        return value;
    }

    private static void assertControlledDetailsRejection(
            Map<String, Object> details,
            String expectedMessage
    ) {
        IllegalArgumentException exception = assertThrows(
                IllegalArgumentException.class,
                () -> errorWithDetails(details)
        );
        assertEquals(expectedMessage, exception.getMessage());
        assertFalse(exception.getMessage().contains("java."));
        assertFalse(exception.getMessage().contains("StackOverflowError"));
        assertFalse(exception.getMessage().contains("PlainJsonValues"));
        assertFalse(exception.getMessage().contains("\n"));
    }

    private static ExecutionError errorWithDetails(Map<String, Object> details) {
        return new ExecutionError(
                ErrorCodes.RUNTIME_INTERNAL,
                "Stable message",
                null,
                null,
                ErrorCategory.INTERNAL,
                false,
                details,
                List.of()
        );
    }

}
