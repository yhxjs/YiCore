/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.exception.BizException;
import com.yicore.engine.component.ComponentArtifactRepository;
import com.yicore.engine.dataaccess.DataOperationRepository;
import com.yicore.engine.security.ResourceAccessService;
import com.yicore.runtime.compile.*;
import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.contract.FieldSchema;
import com.yicore.runtime.execute.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FlowFragmentPlannerTest {
    private final ObjectMapper json = new ObjectMapper();
    private final MutableComponentRegistry registry = registry();
    private final Map<String, ComponentDefinition> definitions = new HashMap<>();
    private final ComponentArtifactRepository components = mock(ComponentArtifactRepository.class);
    private final DefaultRuntimeCompiler runtime = new DefaultRuntimeCompiler(registry, new ChainDefinitionResolver() {
        @Override public ComponentDefinition resolveComponent(String code, String version) { return definitions.get(code); }
    });
    private final FlowDocumentCompiler compiler = new FlowDocumentCompiler(json, components, mock(ResourceAccessService.class), runtime, mock(DataOperationRepository.class));
    private final FlowFragmentPlanner planner = new FlowFragmentPlanner(json, compiler);
    private static final Map<String, Object> TEXT = Map.of("type", "string");

    @Test void extractionPreservesCleansingNestedMappingAndLiteralTemplateText() {
        var doc = document(false);
        var plan = planner.plan(doc, Set.of("clean"), Map.of("in1", "customerName"), Map.of("out1", "standardName"), "normalize_customer", "客户清洗", "source_flow");
        assertTrue(plan.callNodeId().matches("C_[a-z0-9]{6}"));
        assertTrue(plan.implementation().nodes().stream().filter(n -> n.kind().equals("START")).allMatch(n -> n.id().matches("S_[a-z0-9]{6}")));
        assertTrue(plan.implementation().nodes().stream().filter(n -> n.kind().equals("END")).allMatch(n -> n.id().matches("E_[a-z0-9]{6}")));
        assertEquals(1, plan.view().inputs().size()); assertEquals(1, plan.view().outputs().size());
        install("normalize_customer", plan);
        for (String input : List.of(" Ada ", "${input.private}", "", "a\nb")) assertEquals(execute(doc, Map.of("name", input)), execute(plan.replacement(), Map.of("name", input)));
        assertEquals("COMPONENT", plan.replacement().nodes().stream().filter(n -> n.id().equals(plan.callNodeId())).findFirst().orElseThrow().kind());
        assertFalse(plan.replacement().nodes().stream().anyMatch(n -> n.id().equals("clean")));
    }
    @Test void optionalAncestorAndExplicitNullKeepTheirOriginalFallbackSemantics() {
        var doc = document(true); var plan = planner.plan(doc, Set.of("clean"), Map.of(), Map.of(), "optional_customer", "可选字段", "source_flow");
        install("optional_customer", plan);
        assertFalse(plan.view().inputs().getFirst().required());
        assertFalse(plan.view().inputs().getFirst().schema().containsKey("default"));
        for (var input : List.of(Map.<String, Object>of(), Map.<String, Object>of("customer", Map.of()), Map.<String, Object>of("customer", Map.of("name", "Ada")))) {
            assertEquals(execute(doc, input), execute(plan.replacement(), input));
        }
    }
    @Test void extractionRewritesArithmeticOperandReferencesAsPublicInputs() {
        var number = Map.of("type", "number");
        var output = Map.of("type", "object", "properties", Map.of("amount", number), "required", List.of("amount"));
        var input = Map.of("type", "object", "properties", Map.of("price", number, "quantity", number), "required", List.of("price", "quantity"));
        var calculation = Map.of("kind", "INPUT", "path", List.of("price"), "steps", List.of(Map.of("function", "MULTIPLY", "version", 1, "operand", Map.of("kind", "INPUT", "path", List.of("quantity")))));
        var doc = json.convertValue(Map.of("documentVersion", "2.0", "inputSchema", input, "outputSchema", output,
                "nodes", List.of(Map.of("id", "start", "kind", "START"), Map.of("id", "calculate", "kind", "MAP", "outputSchema", output, "inputs", Map.of("amount", calculation)),
                        Map.of("id", "end", "kind", "END", "inputs", Map.of("amount", Map.of("kind", "NODE", "nodeId", "calculate", "path", List.of("amount"))))),
                "edges", List.of(edge("start", "calculate", "NEXT"), edge("calculate", "end", "NEXT"))), FlowDocument.class);
        var plan = planner.plan(doc, Set.of("calculate"), Map.of("in1", "first", "in2", "second"), Map.of(), "calculate_amount", "计算金额", "source_flow");
        assertEquals(2, plan.view().inputs().size()); install("calculate_amount", plan);
        assertEquals(execute(doc, Map.of("price", 12.5, "quantity", 3)), execute(plan.replacement(), Map.of("price", 12.5, "quantity", 3)));
    }
    @Test void rejectsMissingBoundariesDisconnectedSelectionsAndIncompleteControlRegions() {
        var doc = document(false);
        assertEquals(400, assertThrows(BizException.class, () -> planner.plan(doc, Set.of("start"), Map.of(), Map.of(), "x", "X", "source_flow")).getCode());
        assertThrows(BizException.class, () -> planner.plan(doc, Set.of("missing"), Map.of(), Map.of(), "x", "X", "source_flow"));
        var tree = json.valueToTree(doc); var nodes = (com.fasterxml.jackson.databind.node.ArrayNode) tree.path("nodes");
        var choice = (com.fasterxml.jackson.databind.node.ObjectNode) nodes.get(1);
        choice.put("kind", "IF"); choice.remove(List.of("outputSchema", "inputs"));
        choice.set("condition", json.valueToTree(Map.of("logic", "RULE", "left", Map.of("kind", "INPUT", "path", List.of("name")), "operator", "NOT_NULL")));
        nodes.add(json.valueToTree(Map.of("id", "jump", "kind", "JUMP")));
        nodes.add(json.valueToTree(Map.of("id", "shared", "kind", "MAP", "outputSchema", doc.outputSchema(), "inputs", Map.of("name", Map.of("kind", "INPUT", "path", List.of("name"))))));
        ((com.fasterxml.jackson.databind.node.ObjectNode) nodes.get(2)).set("inputs", json.valueToTree(Map.of("name", Map.of("kind", "NODE", "nodeId", "shared", "path", List.of("name")))));
        ((com.fasterxml.jackson.databind.node.ObjectNode) tree).set("edges", json.valueToTree(List.of(edge("start", "clean", "NEXT"), edge("clean", "jump", "TRUE"), edge("clean", "shared", "FALSE"), edge("jump", "shared", "NEXT"), edge("shared", "end", "NEXT"))));
        var branch = json.convertValue(tree, FlowDocument.class);
        assertThrows(BizException.class, () -> planner.plan(branch, Set.of("clean"), Map.of(), Map.of(), "x", "X", "source_flow"));
        assertThrows(BizException.class, () -> planner.plan(branch, Set.of("clean", "shared"), Map.of(), Map.of(), "x", "X", "source_flow"));
        var plan = planner.plan(branch, Set.of("clean", "jump", "shared"), Map.of(), Map.of(), "branch", "完整分支", "source_flow"); install("branch", plan);
        assertEquals(execute(branch, Map.of("name", "Ada")), execute(plan.replacement(), Map.of("name", "Ada")));
    }
    private void install(String code, FlowFragmentPlanner.Plan plan) {
        var ir = compiler.compile(plan.implementation(), "private_" + code, "Private", 1).ir();
        var definition = new ComponentDefinition(new ComponentInvocation(code, "1", new FieldSchema(plan.implementation().inputSchema()), new FieldSchema(plan.implementation().outputSchema())), ir);
        definitions.put(code, definition); when(components.resolve(code, "1")).thenReturn(definition);
    }
    private Map<String, Object> execute(FlowDocument document, Map<String, Object> input) {
        var compiled = compiler.compile(document, "test", "Test", 1);
        var result = new TreeChainRuntime(runtime, registry).execute(runtime.compile(compiled.ir()), input, ExecutionOptions.defaults());
        assertEquals(ExecutionStatus.SUCCEEDED, result.status(), String.valueOf(result.error())); return result.output();
    }
    private FlowDocument document(boolean optional) {
        var schema = Map.<String, Object>of("type", "object", "properties", Map.of("name", TEXT), "required", List.of("name"));
        var input = optional ? Map.of("type", "object", "properties", Map.of("customer", Map.of("type", "object", "properties", Map.of("name", Map.of("type", "string", "default", "child-default"))))) : schema;
        var binding = new LinkedHashMap<String, Object>(Map.of("kind", "INPUT", "path", optional ? List.of("customer", "name") : List.of("name"), "steps", List.of(Map.of("function", "TRIM", "version", 1), Map.of("function", "UPPER", "version", 1))));
        if (optional) { binding.put("hasDefault", true); binding.put("defaultValue", "missing-parent"); }
        return json.convertValue(Map.of("documentVersion", "2.0", "inputSchema", input, "outputSchema", schema,
                "nodes", List.of(Map.of("id", "start", "kind", "START"), Map.of("id", "clean", "kind", "MAP", "name", "清洗姓名", "outputSchema", schema, "inputs", Map.of("name", binding)),
                        Map.of("id", "end", "kind", "END", "inputs", Map.of("name", Map.of("kind", "NODE", "nodeId", "clean", "path", List.of("name"))))),
                "edges", List.of(edge("start", "clean", "NEXT"), edge("clean", "end", "NEXT"))), FlowDocument.class);
    }
    private static Map<String, Object> edge(String from, String to, String port) { return Map.of("id", from + to + port, "source", from, "target", to, "port", port); }
    private static MutableComponentRegistry registry() { var result = new MutableComponentRegistry(); var fields = new FieldBindingComponent(); result.register(fields); result.register(new FlowOutputComponent(fields)); result.register(new LoopResultComponent()); return result; }
}
