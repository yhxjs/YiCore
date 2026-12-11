/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.component.ComponentArtifactRepository;
import com.yicore.engine.dataaccess.DataOperationRepository;
import com.yicore.engine.security.ResourceAccessService;
import com.yicore.runtime.compile.DefaultRuntimeCompiler;
import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.execute.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class FlowProcessingTest {
    private final ObjectMapper json = new ObjectMapper();
    private final MutableComponentRegistry registry = registry();
    private final DefaultRuntimeCompiler runtime = new DefaultRuntimeCompiler(registry, (code, version) -> null);
    private final FlowDocumentCompiler compiler = new FlowDocumentCompiler(json, mock(ComponentArtifactRepository.class), mock(ResourceAccessService.class), runtime, mock(DataOperationRepository.class));
    private static final Map<String, Object> TEXT = Map.of("type", "string"), INTEGER = Map.of("type", "integer");

    @Test void transformsTypedFieldsConstructsNestedObjectsAndRecordsFunctionVersions() {
        var output = object(Map.of("customer", object(Map.of("name", TEXT, "amount", Map.of("type", "number")))));
        var name = binding("INPUT", List.of("name"), List.of(step("TRIM"), step("UPPER")));
        var amount = binding("INPUT", List.of("amount"), List.of(step("TRIM"), step("TO_NUMBER")));
        var doc = json.convertValue(Map.of("documentVersion", "2.0", "inputSchema", object(Map.of("name", TEXT, "amount", TEXT)), "outputSchema", output,
                "nodes", List.of(Map.of("id", "start", "kind", "START"), Map.of("id", "end", "kind", "END", "inputs", Map.of("customer", Map.of("kind", "OBJECT", "fields", Map.of("name", name, "amount", amount))))),
                "edges", List.of(edge("start", "end"))), FlowDocument.class);
        var compiled = compiler.compile(doc, "processing", "Processing", 1);
        var result = execute(compiled, Map.of("name", "  Ada  ", "amount", " 12.50 "));
        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals("ADA", ((Map<?, ?>) result.output().get("customer")).get("name"));
        assertEquals(new java.math.BigDecimal("12.50"), ((Map<?, ?>) result.output().get("customer")).get("amount"));
        assertTrue(compiled.dependencies().contains(Map.of("kind", "TRANSFORM", "code", "TO_NUMBER", "version", "1")));
        assertEquals(ExecutionStatus.FAILED, execute(compiled, Map.of("name", "Ada", "amount", "invalid")).status());
    }
    @Test void distinguishesMissingNullEmptyAndRejectsPrecisionLossOrInvalidDates() {
        assertNull(FlowTransforms.apply(null, List.of(step("TRIM"))));
        assertEquals("fallback", FlowTransforms.apply("  ", List.of(step("TRIM"), step("EMPTY_TO_NULL"), Map.of("function", "NULL_DEFAULT", "version", 1, "value", "fallback"))));
        assertEquals("2024-02-29", FlowTransforms.apply("2024/02/29", List.of(Map.of("function", "DATE_ISO", "version", 1, "format", "yyyy/MM/dd"))));
        assertThrows(IllegalArgumentException.class, () -> FlowTransforms.apply("2023/02/29", List.of(Map.of("function", "DATE_ISO", "version", 1, "format", "yyyy/MM/dd"))));
        assertThrows(IllegalArgumentException.class, () -> FlowTransforms.apply("9007199254740993", List.of(step("TO_NUMBER"))));
        assertEquals("9007199254740993.01", FlowTransforms.apply("9007199254740993.0100", List.of(step("DECIMAL_TEXT"))));
        assertEquals("2026-12-06T02:00:00Z", FlowTransforms.apply("2026-12-06T10:00:00+08:00", List.of(step("DATETIME_UTC"))));
        assertThrows(IllegalArgumentException.class, () -> FlowTransforms.apply("yes", List.of(step("TO_BOOLEAN"))));
        assertThrows(IllegalArgumentException.class, () -> FlowTransforms.outputSchema(INTEGER, List.of(step("TRIM"))));
        assertThrows(IllegalArgumentException.class, () -> FlowTransforms.apply("Ada", List.of(Map.of("function", "TRIM", "version", 2))));
    }
    @Test void extractsJsonAndCalculatesWithOtherFieldsThroughTheCompiledRuntime() {
        var steps = List.of(
                Map.<String, Object>of("function", "JSON_GET", "version", 1, "path", "/items/0/price", "schema", Map.of("type", "number")),
                Map.<String, Object>of("function", "MULTIPLY", "version", 1, "operand", Map.of("kind", "INPUT", "path", List.of("quantity"))),
                arithmetic("ADD", 1.5), arithmetic("SUBTRACT", 1), arithmetic("DIVIDE", 2), Map.<String, Object>of("function", "ROUND", "version", 1, "digits", 2));
        var compiled = compiler.compile(calculationDocument(steps), "calculation", "计算金额", 1);
        var result = execute(compiled, Map.of("payload", "{\"items\":[{\"price\":12.5}]}", "quantity", 3));
        assertEquals(ExecutionStatus.SUCCEEDED, result.status(), String.valueOf(result.error()));
        assertEquals(new java.math.BigDecimal("19.00"), result.output().get("amount"));
        assertTrue(compiled.dependencies().contains(Map.of("kind", "TRANSFORM", "code", "JSON_GET", "version", "1")));
        assertTrue(compiled.dependencies().contains(Map.of("kind", "TRANSFORM", "code", "MULTIPLY", "version", "1")));
        assertEquals(ExecutionStatus.FAILED, execute(compiled, Map.of("payload", "{\"items\":[]}", "quantity", 3)).status());
        assertEquals(ExecutionStatus.FAILED, execute(compiled, Map.of("payload", "invalid", "quantity", 3)).status());
        var division = compiler.compile(calculationDocument(List.of(Map.of("function", "JSON_GET", "version", 1, "path", "/amount", "schema", Map.of("type", "number")),
                Map.of("function", "DIVIDE", "version", 1, "operand", Map.of("kind", "INPUT", "path", List.of("quantity"))))), "divide", "除法", 1);
        assertEquals(ExecutionStatus.FAILED, execute(division, Map.of("payload", "{\"amount\":10}", "quantity", 0)).status());
        var literal = json.valueToTree(calculationDocument(List.of(Map.of("function", "MULTIPLY", "version", 1, "operand", Map.of("kind", "INPUT", "path", List.of("quantity"))))));
        var literalBinding = (com.fasterxml.jackson.databind.node.ObjectNode) literal.at("/nodes/1/inputs/amount");
        literalBinding.put("kind", "CONSTANT").put("value", 12.5); literalBinding.remove("path");
        var literalResult = execute(compiler.compile(json.convertValue(literal, FlowDocument.class), "literal", "固定值运算", 1), Map.of("payload", "unused", "quantity", 3));
        assertEquals(ExecutionStatus.SUCCEEDED, literalResult.status(), String.valueOf(literalResult.error()));
        assertEquals(new java.math.BigDecimal("37.5"), literalResult.output().get("amount"));
    }
    @Test void jsonExtractionHandlesContainersEscapedKeysAndRejectsInvalidValues() {
        var number = Map.<String, Object>of("type", "number");
        var get = Map.<String, Object>of("function", "JSON_GET", "version", 1, "path", "/0/a~1b", "schema", number);
        assertEquals(7, FlowTransforms.apply(List.of(Map.of("a/b", 7)), List.of(get)));
        var nested = Map.<String, Object>of("function", "JSON_GET", "version", 1, "path", "/data", "schema", object(Map.of("name", TEXT)));
        assertEquals(Map.of("name", "Ada"), FlowTransforms.apply("{\"data\":{\"name\":\"Ada\",\"ignored\":true}}", List.of(nested)));
        assertThrows(IllegalArgumentException.class, () -> FlowTransforms.apply("[]", List.of(get)));
        assertThrows(IllegalArgumentException.class, () -> FlowTransforms.apply("[{\"a/b\":\"seven\"}]", List.of(get)));
        assertThrows(IllegalArgumentException.class, () -> FlowTransforms.apply("[{\"a/b\":7}] {}", List.of(get)));
        assertThrows(IllegalArgumentException.class, () -> FlowTransforms.outputSchema(TEXT, List.of(Map.of("function", "JSON_GET", "version", 1, "path", "data.name", "schema", TEXT))));
        assertThrows(IllegalArgumentException.class, () -> FlowTransforms.apply(4, List.of(arithmetic("DIVIDE", 0))));
        assertThrows(IllegalArgumentException.class, () -> FlowTransforms.apply(4, List.of(arithmetic("MODULO", 0))));
        assertEquals(new java.math.BigDecimal("1"), FlowTransforms.apply(7, List.of(arithmetic("MODULO", 3))));
        assertEquals(new java.math.BigDecimal("0.333333333333"), FlowTransforms.apply(1, List.of(arithmetic("DIVIDE", 3))));
        assertThrows(IllegalArgumentException.class, () -> FlowTransforms.apply(999999999999999L, List.of(arithmetic("MULTIPLY", 10))));
        assertEquals("number", FlowTransforms.outputSchema(TEXT, List.of(get)).get("type"));
    }
    @Test void arithmeticOperandsRespectAvailabilityTypesAndSensitiveFields() {
        var get = Map.<String, Object>of("function", "JSON_GET", "version", 1, "path", "/price", "schema", Map.of("type", "number"));
        for (var operand : List.of(Map.of("kind", "INPUT", "path", List.of("payload")), Map.of("kind", "NODE", "nodeId", "end", "path", List.of("amount")),
                Map.of("kind", "CONSTANT", "value", 1, "steps", List.of(step("TO_NUMBER"))))) {
            assertThrows(FlowDocumentCompiler.InvalidDocument.class, () -> compiler.compile(calculationDocument(List.of(get, Map.of("function", "ADD", "version", 1, "operand", operand))), "invalid", "无效参数", 1));
        }
        var doc = json.valueToTree(calculationDocument(List.of(get, Map.of("function", "ADD", "version", 1, "operand", Map.of("kind", "INPUT", "path", List.of("quantity"))))));
        ((com.fasterxml.jackson.databind.node.ObjectNode) doc.at("/inputSchema/properties/quantity")).put("x-sensitive", true);
        assertEquals("SENSITIVE_BINDING", assertThrows(FlowDocumentCompiler.InvalidDocument.class, () -> compiler.compile(json.convertValue(doc, FlowDocument.class), "private", "敏感运算", 1)).diagnostic().code());
        var secretSource = object(Map.of("secret", Map.of("type", "number", "x-sensitive", true)));
        assertEquals(true, FlowTransforms.outputSchema(secretSource, List.of(Map.of("function", "JSON_GET", "version", 1, "path", "/secret", "schema", Map.of("type", "number")))).get("x-sensitive"));
    }
    private FlowDocument calculationDocument(List<Map<String, Object>> steps) {
        var output = object(Map.of("amount", Map.of("type", "number")));
        return json.convertValue(Map.of("documentVersion", "2.0", "inputSchema", object(Map.of("payload", TEXT, "quantity", INTEGER)), "outputSchema", output,
                "nodes", List.of(Map.of("id", "start", "kind", "START"), Map.of("id", "map", "kind", "MAP", "outputSchema", output, "inputs", Map.of("amount", binding("INPUT", List.of("payload"), steps))),
                        Map.of("id", "end", "kind", "END", "inputs", Map.of("amount", Map.of("kind", "NODE", "nodeId", "map", "path", List.of("amount"))))),
                "edges", List.of(edge("start", "map"), edge("map", "end"))), FlowDocument.class);
    }
    private static Map<String, Object> arithmetic(String function, Number operand) { return Map.of("function", function, "version", 1, "operand", Map.of("kind", "CONSTANT", "value", operand)); }
    @Test void collectionFiltersMapsDeduplicatesAndExplicitlyCollectsBadRecords() {
        var compiled = collection("COLLECT", 10);
        var result = execute(compiled, Map.of("rows", List.of(row(" Ada ", "12", true), row("ADA", "12", true), row("bad", "not-number", true), row("filtered", "2", false), row("Bea", "3", true))));
        assertEquals(ExecutionStatus.SUCCEEDED, result.status(), String.valueOf(result.error()));
        var items = (List<?>) result.output().get("items"); assertEquals(2, items.size()); assertEquals("ADA", ((Map<?, ?>) items.getFirst()).get("name"));
        assertEquals(List.of(Map.of("index", 2, "code", "RECORD_INVALID")), result.output().get("errors"));
        assertEquals(3, result.output().get("skipped"));
        assertFalse(result.output().toString().contains("not-number"));
        assertEquals(ExecutionStatus.SUCCEEDED, execute(compiled, Map.of("rows", List.of())).status());
    }
    @Test void collectionFailAndSkipPoliciesAreDistinctAndRecordLimitsNeverTruncate() {
        var rows = Map.<String, Object>of("rows", List.of(row("bad", "invalid", true), row("ok", "1", true)));
        assertEquals(ExecutionStatus.FAILED, execute(collection("FAIL", 10), rows).status());
        var skipped = execute(collection("SKIP", 10), rows);
        assertEquals(ExecutionStatus.SUCCEEDED, skipped.status()); assertEquals(List.of(), skipped.output().get("errors")); assertEquals(1, skipped.output().get("skipped"));
        assertEquals(ExecutionStatus.FAILED, execute(collection("SKIP", 1), rows).status());
    }
    @Test void collectionIsRestrictedToComponentRulesAndValidatesItsSourceAndBounds() {
        assertEquals("NODE_KIND", assertThrows(FlowDocumentCompiler.InvalidDocument.class,
                () -> compiler.compile(collectionDocument("COLLECT", 10), "batch", "Batch", 1)).diagnostic().code());
        assertEquals("COLLECTION_POLICY", assertThrows(FlowDocumentCompiler.InvalidDocument.class,
                () -> collection("COLLECT", 1001)).diagnostic().code());
        var tree = json.valueToTree(collectionDocument("COLLECT", 10));
        ((com.fasterxml.jackson.databind.node.ObjectNode) tree.at("/nodes/1/collection/source")).put("kind", "ITEM");
        assertEquals("BINDING_UNAVAILABLE", assertThrows(FlowDocumentCompiler.InvalidDocument.class,
                () -> compiler.compileComponent(json.convertValue(tree, FlowDocument.class), "batch", "Batch", 1)).diagnostic().code());
    }
    private FlowDocumentCompiler.Compilation collection(String policy, int limit) {
        return compiler.compileComponent(collectionDocument(policy, limit), "batch", "Batch", 1);
    }
    private FlowDocument collectionDocument(String policy, int limit) {
        var inputItem = object(Map.of("name", TEXT, "amount", TEXT, "active", Map.of("type", "boolean")));
        var outputItem = object(Map.of("name", TEXT, "amount", INTEGER));
        var result = object(Map.of("items", Map.of("type", "array", "items", outputItem), "errors", Map.of("type", "array", "items", object(Map.of("index", INTEGER, "code", TEXT))), "skipped", INTEGER));
        var list = Map.of("id", "list", "kind", "COLLECTION", "outputSchema", outputItem,
                "collection", Map.of("source", Map.of("kind", "INPUT", "path", List.of("rows")), "maxItems", limit, "failurePolicy", policy, "distinctPaths", List.of(List.of("name"))),
                "condition", Map.of("logic", "RULE", "left", Map.of("kind", "ITEM", "path", List.of("active")), "operator", "EQ", "right", Map.of("kind", "CONSTANT", "value", true)),
                "inputs", Map.of("name", binding("ITEM", List.of("name"), List.of(step("TRIM"), step("UPPER"))), "amount", binding("ITEM", List.of("amount"), List.of(step("TO_INTEGER")))));
        var bindings = new LinkedHashMap<String, Object>();
        for (String field : List.of("items", "errors", "skipped")) bindings.put(field, Map.of("kind", "NODE", "nodeId", "list", "path", List.of(field)));
        return json.convertValue(Map.of("documentVersion", "2.0", "inputSchema", object(Map.of("rows", Map.of("type", "array", "items", inputItem))), "outputSchema", result,
                "nodes", List.of(Map.of("id", "start", "kind", "START"), list, Map.of("id", "end", "kind", "END", "inputs", bindings)),
                "edges", List.of(edge("start", "list"), edge("list", "end"))), FlowDocument.class);
    }
    private static Map<String, Object> row(String name, String amount, boolean active) { return Map.of("name", name, "amount", amount, "active", active); }
    private static Map<String, Object> object(Map<String, Object> properties) { return Map.of("type", "object", "properties", properties, "required", new ArrayList<>(properties.keySet())); }
    private static Map<String, Object> step(String function) { return Map.of("function", function, "version", 1); }
    private static Map<String, Object> binding(String kind, List<String> path, List<Map<String, Object>> steps) { return Map.of("kind", kind, "path", path, "steps", steps); }
    private static Map<String, Object> edge(String source, String target) { return Map.of("id", source + target, "source", source, "target", target); }
    private ExecutionResult execute(FlowDocumentCompiler.Compilation compiled, Map<String, Object> input) { return new TreeChainRuntime(runtime, registry).execute(runtime.compile(compiled.ir()), input, ExecutionOptions.defaults()); }
    private MutableComponentRegistry registry() { var result = new MutableComponentRegistry(); var binding = new FieldBindingComponent(); result.register(binding); result.register(new FlowOutputComponent(binding)); result.register(new CollectionProcessingComponent(json)); result.register(new LoopResultComponent()); return result; }

    @TempDir Path directory;

    @Test void rejectsExtremeExponentsWithoutExhaustingTheHeap() throws Exception {
        String executable = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        Path output = directory.resolve("number-probe.log");
        Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", executable).toString(),
                "-Xmx64m", "-cp", System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
                ExponentProbe.class.getName()).redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            assertTrue(process.waitFor(30, TimeUnit.SECONDS), "numeric expansion probe must terminate");
            assertEquals(0, process.exitValue(), () -> {
                try { return Files.readString(output); }
                catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
            });
        } finally {
            process.destroyForcibly();
        }
    }

    @Test void preservesPlainTextAndDecimalPrecisionBoundaries() {
        for (String value : List.of("0", "0.00", "12.50", "-0.125", "1E+20", "0E+20", "1E-18")) {
            BigDecimal number = new BigDecimal(value);
            assertEquals(number.toPlainString(), FlowTransforms.apply(number, List.of(step("TO_STRING"))));
            assertEquals(number.stripTrailingZeros().toPlainString(), FlowTransforms.apply(number, List.of(step("DECIMAL_TEXT"))));
        }
        assertEquals("1" + "0".repeat(37), FlowTransforms.apply(new BigDecimal("1E+37"), List.of(step("DECIMAL_TEXT"))));
        assertThrows(IllegalArgumentException.class, () -> FlowTransforms.apply(new BigDecimal("1E+38"), List.of(step("DECIMAL_TEXT"))));
        assertThrows(IllegalArgumentException.class, () -> FlowTransforms.apply(new BigDecimal("1E-19"), List.of(step("TO_NUMBER"))));
        assertEquals(new BigDecimal("100"), FlowTransforms.apply(new BigDecimal("1E+2"), List.of(step("TO_NUMBER"))));
        assertThrows(IllegalArgumentException.class, () -> FlowTransforms.apply("1e2", List.of(step("TO_NUMBER"))));
    }

    @Test void boundsExpandedTextIncludingDecimalPointSignAndZero() {
        for (String value : List.of("1E+65535", "1E-65534", "-1E-65533", "0E-65534")) {
            String result = (String) FlowTransforms.apply(new BigDecimal(value), List.of(step("TO_STRING")));
            assertEquals(65536, result.length());
        }
        for (String value : List.of("1E+65536", "1E-65535", "-1E-65534", "0E-65535")) {
            assertThrows(IllegalArgumentException.class, () -> FlowTransforms.apply(new BigDecimal(value), List.of(step("TO_STRING"))));
        }
        assertEquals("0", FlowTransforms.apply(new BigDecimal(BigInteger.ZERO, Integer.MIN_VALUE), List.of(step("TO_STRING"))));
    }

    /** 独立小堆隔离恶意数值，避免耗尽测试进程内存。 */
    public static class ExponentProbe {
        public static void main(String[] args) {
            var extraction = Map.<String, Object>of("function", "JSON_GET", "version", 1, "path", "/x", "schema", Map.of("type", "number"));
            for (String exponent : List.of("1e-100000000", "-1e-100000000", "1e100000000")) {
                for (String function : List.of("TO_STRING", "TO_NUMBER", "TO_INTEGER", "DECIMAL_TEXT")) {
                    assertThrows(IllegalArgumentException.class,
                            () -> FlowTransforms.apply("{\"x\":" + exponent + "}", List.of(extraction, step(function))));
                }
            }
            for (int scale : List.of(Integer.MIN_VALUE, Integer.MAX_VALUE)) {
                var number = new BigDecimal(BigInteger.ONE, scale);
                for (String function : List.of("TO_STRING", "TO_NUMBER", "TO_INTEGER", "DECIMAL_TEXT")) {
                    assertThrows(IllegalArgumentException.class, () -> FlowTransforms.apply(number, List.of(step(function))));
                }
                assertThrows(IllegalArgumentException.class, () -> FlowTransforms.apply(number,
                        List.of(Map.of("function", "ROUND", "version", 1, "digits", 2))));
                assertThrows(IllegalArgumentException.class, () -> FlowTransforms.apply(1,
                        List.of(Map.of("function", "ADD", "version", 1, "operand", Map.of("kind", "CONSTANT", "value", number)))));
            }
        }
    }
}
