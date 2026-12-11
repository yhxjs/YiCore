/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.worker;

import com.yicore.script.api.protocol.ProtocolCodec;
import com.yicore.script.api.protocol.ReadyMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ScriptWorkerMainTest {
    @Test
    void factoryCreatesSupportedLanguages() {
        assertEquals("GroovyScriptExecutor", LanguageExecutorFactory.create("groovy", OutputStream.nullOutputStream()).getClass().getSimpleName());
        assertEquals("GraalJsScriptExecutor", LanguageExecutorFactory.create("js", OutputStream.nullOutputStream()).getClass().getSimpleName());
    }

    @Test
    void unknownLanguageIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> LanguageExecutorFactory.create("ruby", OutputStream.nullOutputStream()));
    }

    @Test
    void mainWritesReadyForJsAndAcceptsEof() throws Exception {
        assertReady("js");
    }

    @Test
    void mainWritesReadyForGroovyAndAcceptsEof() throws Exception {
        assertReady("groovy");
    }

    private void assertReady(String language) throws Exception {
        ByteArrayOutputStream protocol = new ByteArrayOutputStream();
        int exit = ScriptWorkerMain.run(
                new String[]{"--language=" + language},
                new ByteArrayInputStream(new byte[0]),
                protocol,
                new ByteArrayOutputStream()
        );

        assertEquals(0, exit);
        ReadyMessage ready = new ProtocolCodec().readReady(
                protocol.toString(StandardCharsets.UTF_8).strip()
        );
        assertEquals(language, ready.language());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidArguments")
    void invalidArgumentsReturnNonZeroWithoutProtocolOutput(String description, String[] arguments) {
        ByteArrayOutputStream protocol = new ByteArrayOutputStream();
        ByteArrayOutputStream diagnostics = new ByteArrayOutputStream();
        int exit = ScriptWorkerMain.run(
                arguments,
                new ByteArrayInputStream(new byte[0]),
                protocol,
                diagnostics
        );

        assertEquals(2, exit);
        assertEquals(0, protocol.size());
        assertEquals("Invalid worker arguments\n", diagnostics.toString(StandardCharsets.UTF_8));
    }

    static Stream<Arguments> invalidArguments() {
        return Stream.of(
                Arguments.of("null argument array", (Object) null),
                Arguments.of("zero arguments", new String[0]),
                Arguments.of("null argument", new String[]{null}),
                Arguments.of("multiple arguments", new String[]{"--language=js", "extra"}),
                Arguments.of("leading whitespace", new String[]{" --language=js"}),
                Arguments.of("trailing whitespace", new String[]{"--language=js "}),
                Arguments.of("unknown language", new String[]{"--language=ruby"})
        );
    }
}
