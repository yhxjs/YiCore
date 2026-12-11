/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.ir;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yicore.runtime.compile.CompileException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VariableDefinitionTest {

    private final IrCodec codec = new IrCodec();



    @Test
    void acceptsEachDirectionWithMatchingPathAndValidMergeCombination() {
        String json = document("""
                [
                  {"path":"input.orderId","type":"string","direction":"INPUT","required":true,"defaultValue":null,"mergePolicy":"REJECT","customStrategy":null,"description":"id"},
                  {"path":"output.total","type":"number","direction":"OUTPUT","required":false,"defaultValue":0,"mergePolicy":"REJECT","customStrategy":null,"description":null},
                  {"path":"vars.cache","type":"json","direction":"LOCAL","required":false,"defaultValue":{},"mergePolicy":"CUSTOM","customStrategy":"cacheMerge","description":null}
                ]
                """);

        IrDocument decoded = codec.decode(json);

        assertEquals(VariableDirection.INPUT, decoded.chain().variables().get(0).direction());
        assertTrue(decoded.chain().variables().get(0).required());
        assertEquals(VariableDirection.OUTPUT, decoded.chain().variables().get(1).direction());
        assertEquals(VariableDirection.LOCAL, decoded.chain().variables().get(2).direction());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "direction-path-mismatch",
            "unsupported-type",
            "required-output",
            "blank-custom-strategy",
            "unexpected-custom-strategy",
            "unexpected-blank-custom-strategy",
            "wrong-default-type",
            "invalid-context-path"
    })
    void rejectsInvalidVariableCombinationsMutatedFromFullFixture(String caseId) throws JsonProcessingException {
        ObjectNode root = fullDocument();
        ObjectNode variable = (ObjectNode) root.at("/chain/variables/0");
        switch (caseId) {
            case "direction-path-mismatch" -> variable.put("path", "vars.order");
            case "unsupported-type" -> variable.put("type", "STRING");
            case "required-output" -> {
                variable.put("path", "output.order");
                variable.put("direction", "OUTPUT");
            }
            case "blank-custom-strategy" -> {
                variable.put("mergePolicy", "CUSTOM");
                variable.put("customStrategy", " ");
            }
            case "unexpected-custom-strategy" -> variable.put("customStrategy", "unexpected");
            case "unexpected-blank-custom-strategy" -> variable.put("customStrategy", " ");
            case "wrong-default-type" -> variable.put("defaultValue", 42);
            case "invalid-context-path" -> variable.put("path", "input..order");
            default -> throw new AssertionError("Unknown invalid variable case " + caseId);
        }

        CompileException error = assertThrows(
                CompileException.class,
                () -> codec.decode(root.toString()),
                caseId
        );

        assertEquals("YC-COMPILE-SCHEMA", error.code(), caseId);
    }

    @ParameterizedTest
    @MethodSource("nonRoundTrippableDefaults")
    void rejectsProgrammaticDocumentsWithNonRoundTrippableDefaults(String caseId, VariableDefinition variable) throws JsonProcessingException {
        IrDocument base = codec.decode(document("[]"));
        IrDocument mutated = new IrDocument(base.schemaVersion(),
                new ChainDefinition(base.chain().code(), base.chain().name(), base.chain().version(), base.chain().root(), List.of(variable)),
                base.limits(), base.ui());
        CompileException error = assertThrows(CompileException.class, () -> codec.encode(mutated), caseId);
        assertEquals("YC-COMPILE-SCHEMA", error.code(), caseId);
    }

    private static Stream<Arguments> nonRoundTrippableDefaults() {
        return Stream.of(
                Arguments.of("number-NaN", variable("number", Double.NaN)),
                Arguments.of("number-positive-infinity", variable("number", Double.POSITIVE_INFINITY)),
                Arguments.of("number-negative-infinity", variable("number", Double.NEGATIVE_INFINITY)),
                Arguments.of("number-float-NaN", variable("number", Float.NaN)),
                Arguments.of("json-nested-thread-state", variable("json", Map.of("nested", Thread.State.NEW))),
                Arguments.of("json-non-string-map-key", variable("json", Map.of(1, "value"))),
                Arguments.of("json-nested-NaN", variable("json", Map.of("nested", Double.NaN))),
                Arguments.of("list-nested-thread-state", variable("list", List.of(Thread.State.NEW)))
        );
    }

    private static VariableDefinition variable(String type, Object defaultValue) {
        return new VariableDefinition("vars.value", type, com.yicore.runtime.ir.VariableDirection.LOCAL, false, defaultValue, MergePolicy.REJECT, null, null);
    }

    private static ObjectNode fullDocument() throws JsonProcessingException {
        return (ObjectNode) new ObjectMapper().readTree(resource("ir/all-nodes.json"));
    }

    private static String document(String variables) {
        return """
                {
                  "schemaVersion":"1.1",
                  "chain":{"code":"variables","name":"Variables","version":"1","root":{"id":"root","type":"THEN"},"variables":%s},
                  "limits":{"timeoutMs":30000,"maxIterations":1000,"maxParallelism":16,"maxDepth":32,"maxNodeExecutions":10000,"maxContextBytes":10485760},
                  "ui":{"positions":{"root":{"x":0,"y":0}},"notes":{},"collapsedNodeIds":[],"viewport":{"x":0,"y":0,"zoom":1}}
                }
                """.formatted(variables);
    }

    private static String resource(String path) {
        try (InputStream stream = VariableDefinitionTest.class.getClassLoader().getResourceAsStream(path)) {
            if (stream == null) {
                throw new AssertionError("Missing test resource " + path);
            }
            return new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new AssertionError("Unable to read test resource " + path, exception);
        }
    }
}
