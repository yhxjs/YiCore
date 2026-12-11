/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.ir;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.runtime.compile.CompileException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IrCodecTest {

    private final IrCodec codec = new IrCodec();

    @Test
    void roundTripsAllNodeTypesAndStronglyTypedUiMetadata() {
        IrDocument decoded = codec.decode(resource("ir/all-nodes.json"));

        assertEquals("1.1", decoded.schemaVersion());
        assertEquals("all-nodes", decoded.chain().code());
        assertEquals("container-1", decoded.chain().root().id());
        assertEquals(NodeType.THEN, decoded.chain().root().type());
        assertEquals(
                java.util.Set.of(NodeType.values()),
                nodeTypes(decoded.chain().root())
        );
        assertEquals(new UiPosition(10, 20), decoded.ui().positions().get("container-1"));
        assertEquals("Root canvas", decoded.ui().notes().get("container-1"));
        assertEquals(List.of("container-1"), decoded.ui().collapsedNodeIds());
        assertEquals(new UiViewport(5, -3, 1.25), decoded.ui().viewport());
        assertEquals(List.of(
                new UiTextAnnotation("annotation:root", "Root annotation", new UiPosition(320, 180), null),
                new UiTextAnnotation("annotation:for", "Loop annotation", new UiPosition(260, 140), "for-1")
        ), decoded.ui().annotations());
        ResiliencePolicy resilience = decoded.chain().root().children().get(0).resilience();
        assertEquals(1_000, resilience.timeoutMs());
        assertEquals(2, resilience.maxRetries());
        assertEquals(50, resilience.retryIntervalMs());

        assertEquals(decoded, codec.decode(codec.encode(decoded)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"notes", "collapsedNodeIds", "annotations"})
    void defaultsOmittedOptionalUiCollectionsToEmpty(String field) throws JsonProcessingException {
        com.fasterxml.jackson.databind.node.ObjectNode root = fullDocument();
        ((com.fasterxml.jackson.databind.node.ObjectNode) root.get("ui")).remove(field);

        UiMetadata ui = codec.decode(root.toString()).ui();

        if ("notes".equals(field)) {
            assertTrue(ui.notes().isEmpty());
        } else if ("collapsedNodeIds".equals(field)) {
            assertTrue(ui.collapsedNodeIds().isEmpty());
        } else {
            assertTrue(ui.annotations().isEmpty());
        }
    }

    @Test
    void normalizesExplicitNullAnnotationsToEmpty() throws JsonProcessingException {
        com.fasterxml.jackson.databind.node.ObjectNode root = fullDocument();
        ((com.fasterxml.jackson.databind.node.ObjectNode) root.get("ui")).putNull("annotations");

        assertTrue(codec.decode(root.toString()).ui().annotations().isEmpty());
    }

    @Test
    void roundTripsLoopAndControlExecutableFields() {
        String json = """
                {
                  "schemaVersion": "1.1",
                  "chain": {"code": "loop-control", "name": "Loop control", "version": "1", "root":
                    {"id": "root", "type": "THEN", "children": [
                      {"id": "for", "type": "FOR", "times": "$.input.times", "body": {"id": "break", "type": "BREAK"}},
                      {"id": "iterator", "type": "ITERATOR", "iterablePath": "$.input.items", "itemVar": "entry", "indexVar": "position", "body": {"id": "iterator-break", "type": "BREAK"}},
                      {"id": "halt", "type": "HALT", "haltStatus": "FAILURE", "haltMessage": "stop"}
                    ]}, "variables": []},
                  "limits": {"timeoutMs":30000,"maxIterations":1000,"maxParallelism":16,"maxDepth":32,"maxNodeExecutions":10000,"maxContextBytes":10485760},
                  "ui": {"positions":{"root":{"x":0,"y":0},"for":{"x":1,"y":1},"break":{"x":2,"y":2},"iterator":{"x":3,"y":3},"iterator-break":{"x":4,"y":4},"halt":{"x":5,"y":5}},"notes":{},"collapsedNodeIds":[],"viewport":{"x":0,"y":0,"zoom":1}}
                }
                """;

        IrDocument decoded = codec.decode(json);
        NodeDefinition forNode = decoded.chain().root().children().get(0);
        NodeDefinition iterator = decoded.chain().root().children().get(1);
        NodeDefinition halt = decoded.chain().root().children().get(2);

        assertEquals("$.input.times", forNode.times());
        assertEquals("$.input.items", iterator.iterablePath());
        assertEquals("entry", iterator.itemVar());
        assertEquals("position", iterator.indexVar());
        assertEquals("FAILURE", halt.haltStatus());
        assertEquals("stop", halt.haltMessage());
        assertEquals(decoded, codec.decode(codec.encode(decoded)));
    }

    @Test
    void rejectsUnknownNodeTypeInFullDocumentWithStableSchemaCode() throws JsonProcessingException {
        com.fasterxml.jackson.databind.node.ObjectNode root = fullDocument();
        ((com.fasterxml.jackson.databind.node.ObjectNode) root.at("/chain/root")).put("type", "UNKNOWN_NODE");

        CompileException error = assertThrows(CompileException.class, () -> codec.decode(root.toString()));

        assertEquals("YC-COMPILE-SCHEMA", error.code());
    }

    @Test
    void rejectsMalformedJsonWithStableSchemaCode() {
        CompileException error = assertThrows(
                CompileException.class,
                () -> codec.decode("{\"schemaVersion\":\"1.1\",\"chain\":")
        );

        assertEquals("YC-COMPILE-SCHEMA", error.code());
    }

    @Test
    void rejectsNullJsonDocumentWithStableSchemaCode() {
        CompileException error = assertThrows(CompileException.class, () -> codec.decode("null"));

        assertEquals("YC-COMPILE-SCHEMA", error.code());
    }

    @Test
    void rejectsUnsupportedSchemaVersionInFullDocumentWithStableSchemaCode() throws JsonProcessingException {
        com.fasterxml.jackson.databind.node.ObjectNode root = fullDocument();
        root.put("schemaVersion", "2.0");

        CompileException error = assertThrows(CompileException.class, () -> codec.decode(root.toString()));

        assertEquals("YC-COMPILE-SCHEMA", error.code());
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "null", "number", "boolean", "array", "object"})
    void rejectsMissingNullOrNonStringSchemaVersion(String caseId) throws JsonProcessingException {
        com.fasterxml.jackson.databind.node.ObjectNode root = fullDocument();
        switch (caseId) {
            case "missing" -> root.remove("schemaVersion");
            case "null" -> root.putNull("schemaVersion");
            case "number" -> root.put("schemaVersion", 1.1);
            case "boolean" -> root.put("schemaVersion", true);
            case "array" -> root.putArray("schemaVersion");
            case "object" -> root.putObject("schemaVersion");
            default -> throw new AssertionError("Unknown schema version case " + caseId);
        }

        CompileException error = assertThrows(CompileException.class, () -> codec.decode(root.toString()), caseId);

        assertEquals("YC-COMPILE-SCHEMA", error.code(), caseId);
    }

    @ParameterizedTest(name = "rejects invalid UI case {0}")
    @MethodSource("invalidUiCases")
    void rejectsEveryInvalidUiFixtureCase(String id, String json) {
        if ("non-finite-position".equals(id) || "non-finite-viewport-coordinate".equals(id)) {
            assertTrue(json.contains("1e309"), id);
            assertTrue(!json.contains("\"Infinity\""), id);
        }

        CompileException error = assertThrows(CompileException.class, () -> codec.decode(json), id);

        assertEquals("YC-COMPILE-SCHEMA", error.code(), id);
    }

    static Stream<org.junit.jupiter.params.provider.Arguments> invalidUiCases() {
        String fixture = resource("ir/invalid-ui-cases.json");
        List<org.junit.jupiter.params.provider.Arguments> cases = new ArrayList<>();

        try (JsonParser parser = new ObjectMapper().getFactory().createParser(fixture)) {
            if (parser.nextToken() != JsonToken.START_OBJECT
                    || parser.nextToken() != JsonToken.FIELD_NAME
                    || !"cases".equals(parser.currentName())
                    || parser.nextToken() != JsonToken.START_ARRAY) {
                throw new AssertionError("Invalid UI fixture shape");
            }

            while (parser.nextToken() != JsonToken.END_ARRAY) {
                if (parser.currentToken() != JsonToken.START_OBJECT) {
                    throw new AssertionError("Invalid UI fixture shape");
                }

                String id = null;
                while (parser.nextToken() != JsonToken.END_OBJECT) {
                    if (parser.currentToken() != JsonToken.FIELD_NAME) {
                        throw new AssertionError("Invalid UI fixture shape");
                    }

                    if ("id".equals(parser.currentName())) {
                        if (parser.nextToken() != JsonToken.VALUE_STRING || id != null) {
                            throw new AssertionError("Invalid UI fixture shape");
                        }
                        id = parser.getText();
                    } else if ("document".equals(parser.currentName())) {
                        if (id == null || parser.nextToken() != JsonToken.START_OBJECT) {
                            throw new AssertionError("Invalid UI fixture shape");
                        }
                        int start = (int) parser.currentTokenLocation().getCharOffset();
                        parser.skipChildren();
                        int end = (int) parser.currentLocation().getCharOffset();
                        String json = fixture.substring(start, end);
                        if (!json.startsWith("{") || !json.endsWith("}")) {
                            throw new AssertionError("Invalid UI fixture shape");
                        }
                        cases.add(org.junit.jupiter.params.provider.Arguments.of(id, json));
                        id = null;
                    } else {
                        throw new AssertionError("Invalid UI fixture shape");
                    }
                }

                if (id != null) {
                    throw new AssertionError("Invalid UI fixture shape");
                }
            }

            if (cases.isEmpty() || parser.nextToken() != JsonToken.END_OBJECT || parser.nextToken() != null) {
                throw new AssertionError("Invalid UI fixture shape");
            }
        } catch (IOException exception) {
            throw new AssertionError("Invalid UI fixture must be valid JSON", exception);
        }

        return cases.stream();
    }

    @Test
    void rejectsAnnotationTextLongerThan255Characters() throws JsonProcessingException {
        com.fasterxml.jackson.databind.node.ObjectNode root = fullDocument();
        com.fasterxml.jackson.databind.node.ArrayNode annotations =
                ((com.fasterxml.jackson.databind.node.ObjectNode) root.get("ui")).putArray("annotations");
        com.fasterxml.jackson.databind.node.ObjectNode annotation = annotations.addObject();
        annotation.put("id", "annotation:long");
        annotation.put("text", "x".repeat(256));
        annotation.putObject("position").put("x", 1).put("y", 2);
        annotation.putNull("scopeOwnerNodeId");

        CompileException error = assertThrows(CompileException.class, () -> codec.decode(root.toString()));

        assertEquals("YC-COMPILE-SCHEMA", error.code());
    }

    static Stream<org.junit.jupiter.params.provider.Arguments> invalidChainIdentities() {
        return Stream.of("code", "name", "version").flatMap(property -> Stream.of(
                org.junit.jupiter.params.provider.Arguments.of(
                        property, com.fasterxml.jackson.databind.node.NullNode.getInstance()),
                org.junit.jupiter.params.provider.Arguments.of(
                        property, com.fasterxml.jackson.databind.node.TextNode.valueOf("")),
                org.junit.jupiter.params.provider.Arguments.of(
                        property, com.fasterxml.jackson.databind.node.TextNode.valueOf(" "))
        ));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"schemaVersion\":\"1.1\",\"chain\":{\"code\":\"x\",\"root\":{\"id\":\"r\",\"type\":\"THEN\"}}} true",
            "{\"schemaVersion\":1.1,\"chain\":{\"code\":\"x\",\"root\":{\"id\":\"r\",\"type\":\"THEN\"}}}",
            "{\"schemaVersion\":\"1.1\"}"
    })
    void rejectsStrictDecoderViolations(String json) {
        CompileException error = assertThrows(CompileException.class, () -> codec.decode(json));

        assertEquals("YC-COMPILE-SCHEMA", error.code());
    }

    @Test
    void rejectsDuplicateJsonKeyInjectedIntoFullFixture() {
        String json = replaceExactlyOnce(
                resource("ir/all-nodes.json"),
                "\"schemaVersion\": \"1.1\",",
                "\"schemaVersion\": \"1.1\",\n  \"schemaVersion\": \"1.1\","
        );

        CompileException error = assertThrows(CompileException.class, () -> codec.decode(json));

        assertEquals("YC-COMPILE-SCHEMA", error.code());
    }

    @ParameterizedTest
    @ValueSource(strings = {"root", "chain", "chain.variables[0]", "limits", "ui", "node", "non-empty-extensions"})
    void rejectsFullDocumentStrictDecoderViolations(String caseId) throws JsonProcessingException {
        com.fasterxml.jackson.databind.node.ObjectNode root = fullDocument();
        com.fasterxml.jackson.databind.node.ObjectNode rootNode =
                (com.fasterxml.jackson.databind.node.ObjectNode) root.get("chain").get("root");
        switch (caseId) {
            case "root" -> root.put("future", true);
            case "chain" -> ((com.fasterxml.jackson.databind.node.ObjectNode) root.get("chain")).put("future", true);
            case "chain.variables[0]" -> ((com.fasterxml.jackson.databind.node.ObjectNode)
                    root.at("/chain/variables/0")).put("future", true);
            case "limits" -> ((com.fasterxml.jackson.databind.node.ObjectNode) root.get("limits")).put("future", true);
            case "ui" -> ((com.fasterxml.jackson.databind.node.ObjectNode) root.get("ui")).put("future", true);
            case "node" -> rootNode.put("future", true);
            case "non-empty-extensions" -> ((com.fasterxml.jackson.databind.node.ObjectNode)
                    rootNode.get("extensions")).put("vendor", true);
            default -> throw new AssertionError("Unknown strict decoder case " + caseId);
        }

        CompileException error = assertThrows(CompileException.class, () -> codec.decode(root.toString()));

        assertEquals("YC-COMPILE-SCHEMA", error.code());
    }

    @Test
    void rejectsMissingRootNodeTypeCreatorProperty() throws JsonProcessingException {
        com.fasterxml.jackson.databind.node.ObjectNode root = fullDocument();
        ((com.fasterxml.jackson.databind.node.ObjectNode) root.at("/chain/root")).remove("type");

        CompileException error = assertThrows(CompileException.class, () -> codec.decode(root.toString()));

        assertEquals("YC-COMPILE-SCHEMA", error.code());
    }

    @ParameterizedTest
    @MethodSource("invalidChainIdentities")
    void rejectsNullOrBlankChainIdentityDuringDecode(
            String property,
            com.fasterxml.jackson.databind.JsonNode value
    ) throws JsonProcessingException {
        com.fasterxml.jackson.databind.node.ObjectNode root = (com.fasterxml.jackson.databind.node.ObjectNode)
                new ObjectMapper().readTree(resource("ir/all-nodes.json"));
        ((com.fasterxml.jackson.databind.node.ObjectNode) root.get("chain")).set(property, value);

        CompileException error = assertThrows(CompileException.class, () -> codec.decode(root.toString()));

        assertEquals("YC-COMPILE-SCHEMA", error.code());
    }

    @ParameterizedTest
    @MethodSource("invalidChainIdentities")
    void rejectsNullOrBlankChainIdentityDuringEncode(
            String property,
            com.fasterxml.jackson.databind.JsonNode value
    ) {
        IrDocument document = codec.decode(resource("ir/all-nodes.json"));
        ChainDefinition chain = document.chain();
        String invalid = value.isNull() ? null : value.textValue();
        ChainDefinition invalidChain = new ChainDefinition(
                property.equals("code") ? invalid : chain.code(),
                property.equals("name") ? invalid : chain.name(),
                property.equals("version") ? invalid : chain.version(),
                chain.root(),
                chain.variables()
        );

        CompileException error = assertThrows(
                CompileException.class,
                () -> codec.encode(new IrDocument("1.1", invalidChain, document.limits(), document.ui()))
        );

        assertEquals("YC-COMPILE-SCHEMA", error.code());
    }

    @ParameterizedTest
    @ValueSource(strings = {"limits", "ui", "name", "version", "variables"})
    void rejectsMissingRequiredFullDocumentProperties(String property) throws JsonProcessingException {
        com.fasterxml.jackson.databind.node.ObjectNode root = (com.fasterxml.jackson.databind.node.ObjectNode)
                new ObjectMapper().readTree(resource("ir/all-nodes.json"));
        if (property.equals("limits") || property.equals("ui")) {
            root.remove(property);
        } else {
            ((com.fasterxml.jackson.databind.node.ObjectNode) root.get("chain")).remove(property);
        }

        CompileException error = assertThrows(CompileException.class, () -> codec.decode(root.toString()));

        assertEquals("YC-COMPILE-SCHEMA", error.code());
    }

    @ParameterizedTest
    @ValueSource(strings = {"scriptCode", "version", "functionLibraryVersion"})
    void rejectsMissingScriptReferenceCreatorProperty(String property) throws JsonProcessingException {
        com.fasterxml.jackson.databind.node.ObjectNode root = fullDocument();
        ((com.fasterxml.jackson.databind.node.ObjectNode)
                root.at("/chain/root/children/10/scriptRef")).remove(property);

        CompileException error = assertThrows(CompileException.class, () -> codec.decode(root.toString()), property);

        assertEquals("YC-COMPILE-SCHEMA", error.code(), property);
    }

    @ParameterizedTest
    @ValueSource(strings = {"root-node-type", "variable-direction"})
    void rejectsNumericEnumValuesInFullDocument(String property) throws JsonProcessingException {
        com.fasterxml.jackson.databind.node.ObjectNode root = fullDocument();
        if ("root-node-type".equals(property)) {
            ((com.fasterxml.jackson.databind.node.ObjectNode) root.at("/chain/root")).put("type", 0);
        } else {
            ((com.fasterxml.jackson.databind.node.ObjectNode) root.at("/chain/variables/0")).put("direction", 0);
        }

        CompileException error = assertThrows(CompileException.class, () -> codec.decode(root.toString()), property);

        assertEquals("YC-COMPILE-SCHEMA", error.code(), property);
    }

    @ParameterizedTest
    @ValueSource(strings = {"position.x", "position.y", "viewport.x", "viewport.y", "viewport.zoom"})
    void rejectsNullPrimitiveUiCoordinatesInFullDocument(String coordinate) throws JsonProcessingException {
        com.fasterxml.jackson.databind.node.ObjectNode root = fullDocument();
        int separator = coordinate.indexOf('.');
        String location = coordinate.substring(0, separator);
        String field = coordinate.substring(separator + 1);
        com.fasterxml.jackson.databind.node.ObjectNode target = "position".equals(location)
                ? (com.fasterxml.jackson.databind.node.ObjectNode) root.at("/ui/positions/container-1")
                : (com.fasterxml.jackson.databind.node.ObjectNode) root.at("/ui/viewport");
        target.putNull(field);

        CompileException error = assertThrows(CompileException.class, () -> codec.decode(root.toString()), coordinate);

        assertEquals("YC-COMPILE-SCHEMA", error.code(), coordinate);
    }

    @ParameterizedTest
    @ValueSource(strings = {"timeoutMs", "maxRetries", "retryIntervalMs"})
    void rejectsMissingResilienceCreatorProperty(String property) throws JsonProcessingException {
        com.fasterxml.jackson.databind.node.ObjectNode root = fullDocument();
        com.fasterxml.jackson.databind.node.ObjectNode resilience =
                ((com.fasterxml.jackson.databind.node.ObjectNode)
                        root.at("/chain/root/children/0/resilience"));
        resilience.remove(property);

        CompileException error = assertThrows(
                CompileException.class,
                () -> codec.decode(root.toString()),
                property
        );

        assertEquals("YC-COMPILE-SCHEMA", error.code(), property);
    }

    @Test
    void rejectsDuplicateNodeIdsAcrossTheFullFixture() throws JsonProcessingException {
        com.fasterxml.jackson.databind.node.ObjectNode root = fullDocument();
        ((com.fasterxml.jackson.databind.node.ObjectNode)
                root.at("/chain/root/children/0")).put("id", "container-1");

        CompileException error = assertThrows(CompileException.class, () -> codec.decode(root.toString()));

        assertEquals("YC-COMPILE-SCHEMA", error.code());
    }

    @Test
    void encodesEquivalentMapsInDeterministicOrder() throws JsonProcessingException {
        IrDocument base = codec.decode("""
                {
                  "schemaVersion": "1.1",
                  "chain": {"code":"deterministic","name":"Deterministic","version":"1","root":{"id":"root","type":"THEN"},"variables":[]},
                  "limits": {"timeoutMs":30000,"maxIterations":1000,"maxParallelism":16,"maxDepth":32,"maxNodeExecutions":10000,"maxContextBytes":10485760},
                  "ui": {"positions":{"root":{"x":0,"y":0}},"notes":{},"collapsedNodeIds":[],"viewport":{"x":0,"y":0,"zoom":1}}
                }
                """);
        Map<String, UiPosition> firstPositions = new LinkedHashMap<>();
        firstPositions.put("root", new UiPosition(1, 2));
        Map<String, UiPosition> secondPositions = new LinkedHashMap<>();
        secondPositions.put("root", new UiPosition(1, 2));
        IrDocument first = new IrDocument(
                "1.1", base.chain(), base.limits(), new UiMetadata(firstPositions, Map.of(), List.of(), null, List.of())
        );
        IrDocument second = new IrDocument(
                "1.1", base.chain(), base.limits(), new UiMetadata(secondPositions, Map.of(), List.of(), null, List.of())
        );

        String firstJson = codec.encode(first);
        String secondJson = codec.encode(second);
        List<String> topLevelFields = new ArrayList<>();
        new ObjectMapper().readTree(firstJson).fieldNames().forEachRemaining(topLevelFields::add);

        assertEquals(firstJson, secondJson);
        assertEquals(List.of("chain", "limits", "schemaVersion", "ui"), topLevelFields);
    }

    @Test
    void rejectsEncodingUnsupportedSchemaVersion() {
        IrDocument document = codec.decode("""
                {
                  "schemaVersion": "1.1",
                  "chain": {"code":"valid","name":"Valid","version":"1","root":{"id":"root","type":"THEN"},"variables":[]},
                  "limits": {"timeoutMs":30000,"maxIterations":1000,"maxParallelism":16,"maxDepth":32,"maxNodeExecutions":10000,"maxContextBytes":10485760},
                  "ui": {"positions":{"root":{"x":0,"y":0}},"notes":{},"collapsedNodeIds":[],"viewport":{"x":0,"y":0,"zoom":1}}
                }
                """);
        IrDocument unsupported = new IrDocument("2.0", document.chain(), document.limits(), document.ui());

        CompileException error = assertThrows(CompileException.class, () -> codec.encode(unsupported));

        assertEquals("YC-COMPILE-SCHEMA", error.code());
    }

    private static String resource(String path) {
        try (InputStream stream = IrCodecTest.class.getClassLoader().getResourceAsStream(path)) {
            if (stream == null) {
                throw new AssertionError("Missing test resource " + path);
            }
            return new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new AssertionError("Unable to read test resource " + path, exception);
        }
    }

    private static com.fasterxml.jackson.databind.node.ObjectNode fullDocument() throws JsonProcessingException {
        return (com.fasterxml.jackson.databind.node.ObjectNode)
                new ObjectMapper().readTree(resource("ir/all-nodes.json"));
    }

    private static String replaceExactlyOnce(String source, String target, String replacement) {
        int index = source.indexOf(target);
        if (index < 0 || index != source.lastIndexOf(target)) {
            throw new AssertionError("Expected exactly one fixture occurrence of " + target);
        }
        return source.substring(0, index) + replacement + source.substring(index + target.length());
    }

    private static java.util.Set<NodeType> nodeTypes(NodeDefinition root) {
        java.util.Set<NodeType> types = new java.util.HashSet<>();
        collectTypes(root, types);
        return types;
    }

    private static void collectTypes(NodeDefinition node, java.util.Set<NodeType> types) {
        if (node == null) {
            return;
        }
        types.add(node.type());
        node.children().forEach(child -> collectTypes(child, types));
        collectTypes(node.body(), types);
        collectTypes(node.condition(), types);
        collectTypes(node.thenBranch(), types);
        collectTypes(node.elseBranch(), types);
        node.cases().values().forEach(child -> collectTypes(child, types));
        collectTypes(node.defaultCase(), types);
        collectTypes(node.catchBody(), types);
        collectTypes(node.finallyBody(), types);
    }

}
