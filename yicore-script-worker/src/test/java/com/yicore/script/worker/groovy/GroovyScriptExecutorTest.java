/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.worker.groovy;

import com.yicore.script.worker.WorkerScriptFailure;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class GroovyScriptExecutorTest {
    @Test
    void createsTheGroovyAstSecurityCustomizer() {
        assertNotNull(new GroovyAstSecurityCustomizer());
    }

    @Test
    void validatesWithoutExecutingTheScriptBody() {
        assertDoesNotThrow(() -> executor().validate("1.intdiv(0)"));
    }

    @Test
    void validationRejectsSyntaxAndUnsafeAstAsCompileFailures() {
        WorkerScriptFailure syntax = assertThrows(
                WorkerScriptFailure.class,
                () -> executor().validate("return [")
        );
        WorkerScriptFailure unsafe = assertThrows(
                WorkerScriptFailure.class,
                () -> executor().validate("System.getenv()")
        );

        assertSafeFailure(syntax, "Script compilation failed");
        assertSafeFailure(unsafe, "Script compilation failed");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "'java -version'.execute()",
            "['java', '-version'].execute()",
            "'java -version'.execute([], null)",
            "['java', '-version'].execute([], null)"
    })
    void validationRejectsGroovyProcessLaunchExtensions(String script) {
        WorkerScriptFailure failure = assertThrows(
                WorkerScriptFailure.class,
                () -> executor().validate(script)
        );

        assertSafeFailure(failure, "Script compilation failed");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "for (java.io.FileReader value in [['audit-marker']]) { }; return 1",
            "for (java.io.FileOutputStream value in [['audit-marker']]) { }; return 1",
            "for (File value in ['audit-marker']) { }; return 1",
            "def files = new java.io.FileReader[] { ['audit-marker'] }; return 1",
            "def files = new java.io.FileReader[1]; return 1",
            "def files = new java.io.FileReader[][] { [['audit-marker']] }; return 1"
    })
    void validationRejectsImplicitLoopVariableCoercionsWithoutRunningThem(String script) {
        assertSafeFailure(assertThrows(WorkerScriptFailure.class,
                () -> executor().validate(script)), "Script compilation failed");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("successfulScripts")
    void executesScriptsWithPlainJsonInputsAndOutputs(
            String description,
            String script,
            Map<String, Object> input,
            Object expected
    ) throws Exception {
        GroovyScriptExecutor executor = executor();

        Object actual = executor.execute(script, input);

        assertEquals(expected, actual);
    }

    Stream<Arguments> successfulScripts() {
        Map<String, Object> nullable = new LinkedHashMap<>();
        nullable.put("value", null);
        return Stream.of(
                Arguments.of(
                        "explicit return",
                        "return [total: input.left + input.right]",
                        Map.of("left", 2, "right", 5),
                        Map.of("total", 7)
                ),
                Arguments.of(
                        "final expression",
                        "[name: input.name, items: [1, 2, 3]]",
                        Map.of("name", "Ada"),
                        Map.of("name", "Ada", "items", List.of(1, 2, 3))
                ),
                Arguments.of("null", "input.value", nullable, null),
                Arguments.of("boolean", "input.value", Map.of("value", true), true),
                Arguments.of("string", "input.value", Map.of("value", "text"), "text"),
                Arguments.of(
                        "at sign in string",
                        "input.value",
                        Map.of("value", "ada@example.test"),
                        "ada@example.test"
                ),
                Arguments.of("finite integer", "input.value", Map.of("value", 42), 42),
                Arguments.of("value conversions and typed closure",
                        "List items = [1, 2]; def length = { String value -> value.length() }; "
                                + "return [total: items.collect { (it as int) * 2 }.sum(), "
                                + "length: length('abc'), item: input.get(input.key)]",
                        Map.of("key", "value", "value", 9),
                        Map.of("total", 6, "length", 3, "item", 9)),
                Arguments.of(
                        "finite decimal",
                        "input.value",
                        Map.of("value", new BigDecimal("12.50")),
                        new BigDecimal("12.50")
                ),
                Arguments.of(
                        "list",
                        "input.items",
                        Map.of("items", List.of(1, "two", false)),
                        List.of(1, "two", false)
                ),
                Arguments.of(
                        "object",
                        "input.person",
                        Map.of("person", Map.of("name", "Lin")),
                        Map.of("name", "Lin")
                ),
                Arguments.of(
                        "nested input",
                        "[price: input.order.lines[0].price]",
                        Map.of("order", Map.of("lines", List.of(Map.of("price", 19)))),
                        Map.of("price", 19)
                )
        );
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("compileFailures")
    void rejectsKnownDangerousEntryPointsAsCompileFailures(String description, String script) {
        WorkerScriptFailure failure = assertThrows(
                WorkerScriptFailure.class,
                () -> executor().execute(script, Map.of("value", "text"))
        );

        assertSafeFailure(failure, "Script compilation failed");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("dynamicDispatchAttempts")
    void rejectsDynamicDispatchDuringValidationAndExecution(String description, String script) {
        assertSafeFailure(assertThrows(WorkerScriptFailure.class,
                () -> executor().validate(script)), "Script compilation failed");
        assertSafeFailure(assertThrows(WorkerScriptFailure.class,
                () -> executor().execute(script, Map.of())), "Script compilation failed");
    }

    Stream<Arguments> dynamicDispatchAttempts() {
        return Stream.of(
                Arguments.of("command execution", """
                        def s = 'cmd /c echo SANDBOX-ESCAPED'
                        def p = s.respondsTo('execute')[0].doMethodInvoke(s, new Object[0])
                        def o = p.respondsTo('getInputStream')[0].doMethodInvoke(p, new Object[0])
                        return o.respondsTo('getText')[0].doMethodInvoke(o, new Object[0])
                        """),
                Arguments.of("file read", """
                        def s = 'file:///sandbox-marker.txt'
                        def u = s.respondsTo('toURL')[0].doMethodInvoke(s, new Object[0])
                        return u.respondsTo('getText')[0].doMethodInvoke(u, new Object[0])
                        """),
                Arguments.of("outbound connection", """
                        def s = 'http://example.invalid/'
                        def u = s.respondsTo('toURL')[0].doMethodInvoke(s, new Object[0])
                        return u.respondsTo('openConnection')[0].doMethodInvoke(u, new Object[0])
                        """),
                Arguments.of("class lookup", "return 'x'.respondsTo('getClass')[0].doMethodInvoke('x', new Object[0])"),
                Arguments.of("direct meta invocation", "return input.doMethodInvoke('x', new Object[0])"),
                Arguments.of("meta property discovery", "return 'x'.hasProperty('class')"),
                Arguments.of("meta method discovery", "return input.getMetaMethod('execute', new Object[0])"),
                Arguments.of("static meta method discovery", "return input.getStaticMetaMethod('getRuntime', new Object[0])")
        );
    }

    Stream<Arguments> compileFailures() {
        return Stream.of(
                Arguments.of("syntax error", "return ["),
                Arguments.of("package declaration", "package blocked\nreturn 1"),
                Arguments.of("import", "import java.time.Instant\nreturn 1"),
                Arguments.of("star import", "import java.time.*\nreturn 1"),
                Arguments.of("static import", "import static java.lang.Math.abs\nreturn 1"),
                Arguments.of("static star import", "import static java.lang.Math.*\nreturn 1"),
                Arguments.of("class definition", "class Exploit { }\nreturn 1"),
                Arguments.of("multiple class definitions", "class First { }\nclass Second { }\nreturn 1"),
                Arguments.of("method definition", "def exploit() { 1 }\nreturn exploit()"),
                Arguments.of("annotation", "@Deprecated\ndef value = 1\nreturn value"),
                Arguments.of("Grab annotation", "@Grab('org.example:missing:1')\nreturn 1"),
                Arguments.of("ASTTest annotation", "@ASTTest({ assert false })\nreturn 1"),
                Arguments.of("closure parameter annotation", "{ @Deprecated value -> value }"),
                Arguments.of(
                        "catch parameter annotation",
                        "try { 1 } catch (@Deprecated RuntimeException failure) { 1 }"
                ),
                Arguments.of("System getenv", "System.getenv()"),
                Arguments.of("Runtime exec", "Runtime.runtime.exec('blocked')"),
                Arguments.of("ProcessBuilder constructor", "new ProcessBuilder('blocked')"),
                Arguments.of("File constructor", "new File('blocked')"),
                Arguments.of("File coercion read", "return ('audit-marker' as File).text"),
                Arguments.of("File coercion write", "def f = ('audit-marker' as File); f.text = 'blocked'"),
                Arguments.of("File cast", "return ((File) 'audit-marker').text"),
                Arguments.of("File declaration", "File f = 'audit-marker'; return f.text"),
                Arguments.of("qualified File declaration", "java.io.File f = 'audit-marker'; return f.text"),
                Arguments.of("File closure parameter", "def f = { File value -> value.text }; return f('audit-marker')"),
                Arguments.of("Class coercion", "return ('java.lang.String' as Class).name"),
                Arguments.of("subscript class", "return ('x')['class'].name"),
                Arguments.of("subscript metaClass", "return ('x')['metaClass']"),
                Arguments.of("subscript MetaClass alias", "return ('x')['MetaClass'].theClass.name"),
                Arguments.of("property MetaClass alias", "return ('x').MetaClass.theClass.name"),
                Arguments.of("computed subscript", "def key = 'cl' + 'ass'; return ('x')[key].name"),
                Arguments.of("explicit getAt", "return ('x').getAt('cl' + 'ass').name"),
                Arguments.of("explicit putAt", "def value = [:]; value.putAt('metaClass', input)"),
                Arguments.of("URL constructor", "new URL('https://example.invalid')"),
                Arguments.of("Thread start", "Thread.start { }"),
                Arguments.of("getClass", "input.getClass()"),
                Arguments.of("class property", "input.class"),
                Arguments.of("metaClass property", "input.metaClass"),
                Arguments.of("classLoader property", "input.classLoader"),
                Arguments.of("getClassLoader", "input.getClassLoader()"),
                Arguments.of("loadClass", "input.loadClass('blocked')"),
                Arguments.of("defineClass", "input.defineClass('blocked')"),
                Arguments.of("forName", "input.forName('blocked')"),
                Arguments.of("getMethod", "input.getMethod('blocked')"),
                Arguments.of("getMethods", "input.getMethods()"),
                Arguments.of("getDeclaredMethod", "input.getDeclaredMethod('blocked')"),
                Arguments.of("getDeclaredMethods", "input.getDeclaredMethods()"),
                Arguments.of("getField", "input.getField('blocked')"),
                Arguments.of("getFields", "input.getFields()"),
                Arguments.of("getDeclaredField", "input.getDeclaredField('blocked')"),
                Arguments.of("getDeclaredFields", "input.getDeclaredFields()"),
                Arguments.of("evaluate", "this.evaluate('return 1')"),
                Arguments.of("run", "this.run()"),
                Arguments.of("invokeMethod", "this.invokeMethod('toString', null)"),
                Arguments.of("getProperty", "this.getProperty('input')"),
                Arguments.of("setProperty", "this.setProperty('value', 1)"),
                Arguments.of("getBinding", "this.getBinding()"),
                Arguments.of("getVariables", "this.getBinding().getVariables()"),
                Arguments.of("closure owner", "def closure = { owner }; closure()"),
                Arguments.of("closure delegate", "def closure = { delegate }; closure()"),
                Arguments.of("closure thisObject", "def closure = { thisObject }; closure()"),
                Arguments.of("closure owner getter", "def closure = { getOwner() }; closure()"),
                Arguments.of("closure delegate getter", "def closure = { getDelegate() }; closure()"),
                Arguments.of("closure thisObject getter", "def closure = { getThisObject() }; closure()"),
                Arguments.of("out property", "out.println('blocked')"),
                Arguments.of("err property", "err.println('blocked')"),
                Arguments.of("direct field access", "input.@class"),
                Arguments.of("setAccessible", "input.setAccessible(true)"),
                Arguments.of("invoke", "input.invoke(null)"),
                Arguments.of("newInstance", "input.newInstance()"),
                Arguments.of("constructor call", "new String('blocked')"),
                Arguments.of("class expression", "String"),
                Arguments.of("static method call", "Math.abs(-1)"),
                Arguments.of("method pointer", "input.&size"),
                Arguments.of("method reference", "input::size"),
                Arguments.of("string toURL file read", "return 'file:///etc/hostname'.toURL().text"),
                Arguments.of("string toURL http request", "return 'http://127.0.0.1:1'.toURL().text"),
                Arguments.of("string toURI openStream", "return 'file:///etc/hostname'.toURI().toURL().openStream()"),
                Arguments.of("openConnection", "input.openConnection()"),
                Arguments.of("openStream", "input.openStream()"),
                Arguments.of("getText", "input.getText()"),
                Arguments.of("getBytes", "input.getBytes()"),
                Arguments.of("readLines", "input.readLines()"),
                Arguments.of("withReader", "input.withReader { it }"),
                Arguments.of("withInputStream", "input.withInputStream { it }"),
                Arguments.of("sleep", "sleep(5000)\nreturn 1")
        );
    }

    @Test
    void rejectsFileCoercionBeforeReadingOrChangingAMarker(@TempDir Path directory) throws Exception {
        Path marker = directory.resolve("marker.txt");
        Files.writeString(marker, "original");
        String literal = marker.toString().replace("\\", "\\\\").replace("'", "\\'");
        for (String body : List.of("return f.text", "f.text = 'changed'; return true")) {
            String script = "def f = ('" + literal + "' as File); " + body;
            assertSafeFailure(assertThrows(WorkerScriptFailure.class,
                    () -> executor().execute(script, Map.of())), "Script compilation failed");
            assertEquals("original", Files.readString(marker));
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("runtimeFailures")
    void mapsExecutionAndJsonValidationProblemsToRuntimeFailures(
            String description,
            String script,
            Map<String, Object> input
    ) {
        WorkerScriptFailure failure = assertThrows(
                WorkerScriptFailure.class,
                () -> executor().execute(script, input)
        );

        assertSafeFailure(failure, "Script execution failed");
    }

    Stream<Arguments> runtimeFailures() {
        List<Object> cyclicInput = new ArrayList<>();
        cyclicInput.add(cyclicInput);
        return Stream.of(
                Arguments.of("division by zero", "1.intdiv(0)", Map.of()),
                Arguments.of("missing variable", "missingValue", Map.of()),
                Arguments.of("missing property", "input.value.missing", Map.of("value", "text")),
                Arguments.of("immutable input", "input.put('value', 2)", Map.of("value", 1)),
                Arguments.of("reassign input", "input = [value: 2]", Map.of("value", 1)),
                Arguments.of("invalid input object", "return null", Map.of("value", new Object())),
                Arguments.of("cyclic input", "return null", Map.of("value", cyclicInput)),
                Arguments.of("closure output", "{ -> 1 }", Map.of()),
                Arguments.of("GString output", "\"value=${input.value}\"", Map.of("value", 1)),
                Arguments.of("NaN output", "0.0d / 0.0d", Map.of()),
                Arguments.of("infinite output", "1.0d / 0.0d", Map.of()),
                Arguments.of("cyclic output", "def value = []; value << value; value", Map.of()),
                Arguments.of("host object output", "this", Map.of())
        );
    }

    @Test
    void routesPrintAndPrintlnOnlyToDiagnostics() throws Exception {
        ByteArrayOutputStream diagnostics = new ByteArrayOutputStream();
        ByteArrayOutputStream systemOutput = new ByteArrayOutputStream();
        PrintStream original = System.out;
        try (PrintStream replacement = new PrintStream(systemOutput, true, StandardCharsets.UTF_8)) {
            System.setOut(replacement);

            Object result = new GroovyScriptExecutor(diagnostics).execute(
                    "print 'first'; println ' second'; return [ok: true]",
                    Map.of()
            );

            assertEquals(Map.of("ok", true), result);
        } finally {
            System.setOut(original);
        }

        assertEquals("first second" + System.lineSeparator(), diagnostics.toString(StandardCharsets.UTF_8));
        assertEquals("", systemOutput.toString(StandardCharsets.UTF_8));
    }

    @Test
    void routesPrintfOnlyToDiagnostics() throws Exception {
        ByteArrayOutputStream diagnostics = new ByteArrayOutputStream();
        ByteArrayOutputStream systemOutput = new ByteArrayOutputStream();
        PrintStream original = System.out;
        try (PrintStream replacement = new PrintStream(systemOutput, true, StandardCharsets.UTF_8)) {
            System.setOut(replacement);

            Object result = new GroovyScriptExecutor(diagnostics).execute(
                    "printf('%s:%d', 'value', 7); return true",
                    Map.of()
            );

            assertEquals(true, result);
        } finally {
            System.setOut(original);
        }

        assertEquals("value:7", diagnostics.toString(StandardCharsets.UTF_8));
        assertEquals("", systemOutput.toString(StandardCharsets.UTF_8));
    }

    @Test
    void usesFreshBindingForEveryExecution() throws Exception {
        GroovyScriptExecutor executor = executor();
        assertEquals("request-one", executor.execute("def leaked = 'request-one'; leaked", Map.of()));

        WorkerScriptFailure failure = assertThrows(
                WorkerScriptFailure.class,
                () -> executor.execute("leaked", Map.of())
        );

        assertSafeFailure(failure, "Script execution failed");
    }

    @Test
    @SuppressWarnings("unchecked")
    void copiesInputAndKeepsItDeeplyImmutableAcrossExecutions() throws Exception {
        List<Object> items = new ArrayList<>(List.of("original"));
        Map<String, Object> mutableInput = new LinkedHashMap<>();
        mutableInput.put("items", items);
        GroovyScriptExecutor executor = executor();

        Object output = executor.execute("input", mutableInput);
        items.set(0, "changed");
        mutableInput.put("added", true);

        assertEquals(Map.of("items", List.of("original")), output);
        assertThrows(UnsupportedOperationException.class,
                () -> ((Map<String, Object>) output).put("blocked", true));
        WorkerScriptFailure mutation = assertThrows(
                WorkerScriptFailure.class,
                () -> executor.execute("input.items.add('blocked')", mutableInput)
        );
        assertSafeFailure(mutation, "Script execution failed");
        assertEquals(List.of("changed"), items);
    }

    private GroovyScriptExecutor executor() {
        return new GroovyScriptExecutor(OutputStream.nullOutputStream());
    }

    private void assertSafeFailure(WorkerScriptFailure failure, String expectedMessage) {
        assertEquals(expectedMessage, failure.getMessage());
        assertNull(failure.getCause());
        assertEquals(0, failure.getStackTrace().length);
        assertTrue(failure.getSuppressed().length == 0);
    }
}
