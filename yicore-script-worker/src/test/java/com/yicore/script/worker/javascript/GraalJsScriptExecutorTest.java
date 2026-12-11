/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.worker.javascript;

import com.yicore.script.worker.WorkerScriptFailure;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GraalJsScriptExecutorTest {
    @Test
    void validatesWithoutExecutingTheFunctionBody() {
        assertDoesNotThrow(() -> executor().validate("throw new Error('must not run');"));
    }

    @Test
    void validationClassifiesSyntaxErrorsAsCompileFailures() {
        WorkerScriptFailure failure = assertThrows(
                WorkerScriptFailure.class,
                () -> executor().validate("return {")
        );

        assertEquals("Script compilation failed", failure.getMessage());
        assertTrue(failure.getCause() == null);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("successfulScripts")
    void executesFunctionBodiesWithPlainJsonValues(
            String description,
            String script,
            Map<String, Object> input,
            Object expected
    ) throws Exception {
        assertEquals(expected, executor().execute(script, input));
    }

    static Stream<Arguments> successfulScripts() {
        return Stream.of(
                Arguments.of("scalar", "return input.left + input.right;", Map.of("left", 2, "right", 5), 7),
                Arguments.of("object", "return { total: input.left + input.right };", Map.of("left", 2, "right", 5), Map.of("total", 7)),
                Arguments.of("list", "return input.items;", Map.of("items", List.of(1, "two", true)), List.of(1, "two", true)),
                Arguments.of(
                        "nested object and scalar",
                        "return { nested: { value: input.value }, scalar: true };",
                        Map.of("value", 7),
                        Map.of("nested", Map.of("value", 7), "scalar", true)
                ),
                Arguments.of("null", "return input.value;", java.util.Collections.singletonMap("value", null), null),
                Arguments.of("no return", "const ignored = 1;", Map.of(), null),
                Arguments.of(
                        "host entry names in string",
                        "return 'Java Packages Polyglot';",
                        Map.of(),
                        "Java Packages Polyglot"
                ),
                Arguments.of(
                        "host entry names in comment",
                        "/* Java.type Packages Polyglot */ return input.value;",
                        Map.of("value", 3),
                        3
                )
        );
    }

    @Test
    void preservesProtoAsJsonProperty() throws Exception {
        assertEquals(
                Map.of("__proto__", Map.of("safe", true)),
                executor().execute("return { ['__proto__']: { safe: true } };", Map.of())
        );
    }

    @Test
    void copiesSharedReferencesAsIndependentJsonBranches() throws Exception {
        assertEquals(
                Map.of("left", Map.of("value", 1), "right", Map.of("value", 1)),
                executor().execute(
                        "const shared = { value: 1 }; return { left: shared, right: shared };",
                        Map.of()
                )
        );
    }

    @Test
    void createsFreshContextForEveryRequest() throws Exception {
        GraalJsScriptExecutor executor = executor();

        assertEquals(null, executor.execute("globalThis.leak = 'request-one';", Map.of()));
        assertEquals(null, executor.execute("return globalThis.leak;", Map.of()));
    }

    @Test
    void isolatesMutatedIntrinsicsBetweenRequests() throws Exception {
        GraalJsScriptExecutor executor = executor();

        assertEquals(null, executor.execute("Number.isFinite = () => true;", Map.of()));
        assertRuntimeFailure(executor, "return NaN;");
    }

    @Test
    void recursivelyFreezesGuestInput() {
        assertRuntimeFailure(
                executor(),
                "input.nested.value = 2; return input;",
                Map.of("nested", Map.of("value", 1))
        );
    }

    @Test
    void classifiesSyntaxErrorsAsCompileFailures() {
        WorkerScriptFailure failure = assertThrows(
                WorkerScriptFailure.class,
                () -> executor().execute("return {", Map.of())
        );

        assertEquals("Script compilation failed", failure.getMessage());
    }

    @Test
    void classifiesThrownErrorsAsRuntimeFailures() {
        assertRuntimeFailure(executor(), "throw new Error('guest detail');");
    }

    @Test
    void classifiesEvalSyntaxErrorsAsRuntimeFailures() {
        assertRuntimeFailure(executor(), "eval('return {');");
    }

    @Test
    void rejectsInvalidOutputAfterUserPollutesIntrinsics() {
        assertRuntimeFailure(executor(), """
                const invalid = new Date(0);
                Number.isFinite = () => true;
                JSON.stringify = () => '\"bypassed\"';
                Object.keys = () => [];
                Object.getPrototypeOf = () => Object.prototype;
                Array.isArray = () => false;
                Date = function () {};
                Promise = function () {};
                WeakSet = function () {
                    return { has: () => false, add: () => undefined };
                };
                return invalid;
                """);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidOutputs")
    void mapsInvalidGuestValuesToRuntimeFailures(String description, String script) {
        WorkerScriptFailure failure = assertThrows(
                WorkerScriptFailure.class,
                () -> executor().execute(script, Map.of())
        );
        assertEquals("Script execution failed", failure.getMessage());
        assertTrue(failure.getCause() == null);
    }

    static Stream<Arguments> invalidOutputs() {
        return Stream.of(
                Arguments.of("function", "return function () {};"),
                Arguments.of("promise", "return Promise.resolve(1);"),
                Arguments.of("date", "return new Date(0);"),
                Arguments.of("bigint", "return 1n;"),
                Arguments.of("non finite", "return NaN;"),
                Arguments.of("cycle", "const value = {}; value.self = value; return value;"),
                Arguments.of("nested undefined", "return { nested: undefined };"),
                Arguments.of("symbol property", "const value = {}; value[Symbol('hidden')] = 1; return value;"),
                Arguments.of(
                        "non-enumerable property",
                        "const value = {}; Object.defineProperty(value, 'hidden', { value: 1 }); return value;"
                ),
                Arguments.of(
                        "object accessor property",
                        "const value = {}; Object.defineProperty(value, 'item', { enumerable: true, get: () => 1 }); return value;"
                ),
                Arguments.of(
                        "array accessor element",
                        "const value = []; Object.defineProperty(value, 0, { enumerable: true, get: () => 1 }); return value;"
                ),
                Arguments.of(
                        "date with changed prototype",
                        "const value = new Date(0); Object.setPrototypeOf(value, Object.prototype); return value;"
                ),
                Arguments.of(
                        "promise with changed prototype",
                        "const value = Promise.resolve(1); Object.setPrototypeOf(value, Object.prototype); return value;"
                ),
                Arguments.of(
                        "map with changed prototype",
                        "const value = new Map(); Object.setPrototypeOf(value, Object.prototype); return value;"
                ),
                Arguments.of(
                        "set with changed prototype",
                        "const value = new Set(); Object.setPrototypeOf(value, Object.prototype); return value;"
                ),
                Arguments.of(
                        "array buffer with changed prototype",
                        "const value = new ArrayBuffer(1); Object.setPrototypeOf(value, Object.prototype); return value;"
                ),
                Arguments.of(
                        "typed array with changed prototype",
                        "const value = new Uint8Array([1]); Object.setPrototypeOf(value, Object.prototype); return value;"
                ),
                Arguments.of(
                        "boxed number with changed prototype and polluted tag",
                        "Object.prototype[Symbol.toStringTag] = 'Object'; const value = new Number(1); Object.setPrototypeOf(value, Object.prototype); return value;"
                ),
                Arguments.of(
                        "boxed boolean with changed prototype and polluted tag",
                        "Object.prototype[Symbol.toStringTag] = 'Object'; const value = new Boolean(true); Object.setPrototypeOf(value, Object.prototype); return value;"
                ),
                Arguments.of(
                        "boxed bigint with changed prototype and polluted tag",
                        "Object.prototype[Symbol.toStringTag] = 'Object'; const value = Object(1n); Object.setPrototypeOf(value, Object.prototype); return value;"
                ),
                Arguments.of(
                        "boxed symbol with changed prototype and polluted tag",
                        "Object.prototype[Symbol.toStringTag] = 'Object'; const value = Object(Symbol('value')); Object.setPrototypeOf(value, Object.prototype); return value;"
                ),
                Arguments.of(
                        "weak map with changed prototype and polluted tag",
                        "Object.prototype[Symbol.toStringTag] = 'Object'; const value = new WeakMap(); Object.setPrototypeOf(value, Object.prototype); return value;"
                ),
                Arguments.of(
                        "weak set with changed prototype and polluted tag",
                        "Object.prototype[Symbol.toStringTag] = 'Object'; const value = new WeakSet(); Object.setPrototypeOf(value, Object.prototype); return value;"
                ),
                Arguments.of(
                        "boxed string",
                        "return new String('value');"
                ),
                Arguments.of(
                        "regular expression",
                        "return /value/;"
                ),
                Arguments.of("load IO", "return load('file:///not-available.js');"),
                Arguments.of("read IO", "return read('/not-available');"),
                Arguments.of("worker thread", "return new Worker('worker.js');"),
                Arguments.of("Java.type", "return Java.type('java.lang.System');"),
                Arguments.of("Packages", "return Packages;"),
                Arguments.of("Polyglot", "return Polyglot;"),
                Arguments.of("native polyglot language", "return Polyglot.eval('llvm', '');")
        );
    }

    @Test
    @ResourceLock(Resources.SYSTEM_OUT)
    void routesConsoleToDiagnosticsOnly() throws Exception {
        ByteArrayOutputStream diagnostics = new ByteArrayOutputStream();
        ByteArrayOutputStream systemOutput = new ByteArrayOutputStream();
        java.io.PrintStream original = System.out;
        try (java.io.PrintStream replacement = new java.io.PrintStream(systemOutput, true, StandardCharsets.UTF_8)) {
            System.setOut(replacement);
            assertEquals(null, new GraalJsScriptExecutor(diagnostics).execute(
                    "console.log('diagnostic'); console.error('failure diagnostic');",
                    Map.of()
            ));
        } finally {
            System.setOut(original);
        }
        assertTrue(diagnostics.toString(StandardCharsets.UTF_8).contains("diagnostic"));
        assertTrue(diagnostics.toString(StandardCharsets.UTF_8).contains("failure diagnostic"));
        assertEquals("", systemOutput.toString(StandardCharsets.UTF_8));
    }

    private GraalJsScriptExecutor executor() {
        return new GraalJsScriptExecutor(OutputStream.nullOutputStream());
    }

    private void assertRuntimeFailure(GraalJsScriptExecutor executor, String script) {
        assertRuntimeFailure(executor, script, Map.of());
    }

    private void assertRuntimeFailure(
            GraalJsScriptExecutor executor,
            String script,
            Map<String, Object> input
    ) {
        WorkerScriptFailure failure = assertThrows(
                WorkerScriptFailure.class,
                () -> executor.execute(script, input)
        );
        assertEquals("Script execution failed", failure.getMessage());
        assertTrue(failure.getCause() == null);
    }
}
