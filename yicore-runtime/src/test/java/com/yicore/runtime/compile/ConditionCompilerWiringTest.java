/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.compile;

import com.yicore.runtime.component.ComponentKind;
import com.yicore.runtime.condition.ComparisonOperator;
import com.yicore.runtime.condition.ConditionLogic;
import com.yicore.runtime.condition.SelectorKind;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.ir.NodeDefinition;
import com.yicore.runtime.ir.NodeType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static com.yicore.runtime.compile.CompilerFixture.component;
import static com.yicore.runtime.compile.CompilerFixture.componentNode;
import static com.yicore.runtime.compile.CompilerFixture.document;
import static com.yicore.runtime.compile.CompilerFixture.node;
import static com.yicore.runtime.compile.CompilerFixture.registry;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConditionCompilerWiringTest {

    @Test
    void compilesEmbeddedIfExpressionFromStableConfigRepresentation() {
        NodeDefinition definition = embeddedIf("if", expression("AND", List.of(
                rule("$.input.order.amount", "GE", 10, null),
                rule("$.input.order.currency", "EQ", null, "$.vars.expectedCurrency")
        )), node("then", NodeType.HALT), null);

        CompiledNode compiled = compiler().compile(document("condition", "1", definition)).root();

        assertNull(compiled.condition());
        assertEquals(ConditionLogic.AND, compiled.conditionExpression().logic());
        assertEquals(ComparisonOperator.GE,
                compiled.conditionExpression().children().getFirst().rule().operator());
        assertEquals(Set.of("$.input.order.amount", "$.input.order.currency", "$.vars.expectedCurrency"),
                compiled.readPaths());
        assertTrue(compiled.config().isEmpty());
        assertThrows(UnsupportedOperationException.class, compiled.conditionExpression().children()::clear);
    }

    @Test
    void compilesMatchesRightPathAndTracksBothReadPaths() {
        CompiledNode compiled = compiler().compile(document("dynamic-regex", "1", embeddedIf(
                "if", rule("$.input.value", "MATCHES", null, "$.input.pattern"),
                node("then", NodeType.HALT), null))).root();

        assertEquals(ComparisonOperator.MATCHES, compiled.conditionExpression().rule().operator());
        assertEquals("$.input.pattern", compiled.conditionExpression().rule().rightPath());
        assertNull(compiled.conditionExpression().rule().rightLiteral());
        assertEquals(Set.of("$.input.value", "$.input.pattern"), compiled.readPaths());
    }

    @Test
    void compilesEmbeddedWhileExpressionAndRequiresExactlyOneRepresentation() {
        var conditionComponent = component("condition", ComponentKind.CONDITION, Set.of(), Set.of());
        DefaultRuntimeCompiler compiler = new DefaultRuntimeCompiler(
                registry(conditionComponent), (code, version) -> null);
        CompiledNode embedded = compiler.compile(document("while", "1", rawWhile(
                "while", null, Map.of("conditionExpression", rule("$.input.ready", "EQ", true, null)),
                node("body", NodeType.BREAK)))).root();

        assertEquals(ComparisonOperator.EQ, embedded.conditionExpression().rule().operator());
        assertEquals(Set.of("$.input.ready"), embedded.readPaths());
        assertSchema(() -> compiler.compile(document("while-none", "1",
                rawWhile("while", null, Map.of(), node("body", NodeType.BREAK)))));
        assertSchema(() -> compiler.compile(document("while-both", "1", rawWhile(
                "while", componentNode("condition-node", "condition", Map.of()),
                Map.of("conditionExpression", rule("$.input.ready", "EQ", true, null)),
                node("body", NodeType.BREAK)))));
    }

    @Test
    void compilesTypedPathAndLiteralSwitchSelectorsAndPreservesCaseOrder() {
        LinkedHashMap<String, NodeDefinition> cases = new LinkedHashMap<>();
        cases.put("B", node("b", NodeType.HALT));
        cases.put("A", node("a", NodeType.HALT));
        CompiledNode path = compiler().compile(document("path", "1",
                embeddedSwitch("switch", selector("PATH", "$.input.tier"), cases, null))).root();
        CompiledNode literal = compiler().compile(document("literal", "1",
                embeddedSwitch("switch", selector("LITERAL", "A"), cases, null))).root();

        assertEquals(SelectorKind.PATH, path.switchSelector().kind());
        assertEquals("$.input.tier", path.switchSelector().value());
        assertEquals(Set.of("$.input.tier"), path.readPaths());
        assertEquals(SelectorKind.LITERAL, literal.switchSelector().kind());
        assertEquals(List.of("B", "A"), List.copyOf(path.cases().keySet()));
    }

    @Test
    void requiresExactlyOneIfConditionAndExactlyOneSwitchSelectorRepresentation() {
        var conditionComponent = component("condition", ComponentKind.CONDITION, Set.of(), Set.of());
        var switchComponent = component("route", ComponentKind.SWITCH, Set.of(), Set.of());
        DefaultRuntimeCompiler compiler = new DefaultRuntimeCompiler(
                registry(conditionComponent, switchComponent), (code, version) -> null);

        assertSchema(() -> compiler.compile(document("if-none", "1",
                rawIf("if", null, Map.of(), node("then", NodeType.HALT), null))));
        assertSchema(() -> compiler.compile(document("if-both", "1",
                rawIf("if", componentNode("condition-node", "condition", Map.of()),
                        Map.of("conditionExpression", rule("$.input.ready", "EQ", true, null)),
                        node("then", NodeType.HALT), null))));
        assertSchema(() -> compiler.compile(document("switch-none", "1",
                rawSwitch("switch", null, Map.of(), Map.of("A", node("a", NodeType.HALT)), null))));
        assertSchema(() -> compiler.compile(document("switch-both", "1",
                rawSwitch("switch", componentNode("selector-node", "route", Map.of()),
                        Map.of("selector", selector("PATH", "$.input.tier")),
                        Map.of("A", node("a", NodeType.HALT)), null))));
    }

    @Test
    void rejectsMalformedEmbeddedExpressionsSelectorsPathsAndRegexAtCompileTime() {
        List<Object> malformedExpressions = List.of(
                Map.of("logic", "UNKNOWN", "children", List.of(rule("$.input.x", "EQ", 1, null))),
                Map.of("logic", "NOT", "children", List.of(
                        rule("$.input.x", "EQ", 1, null), rule("$.input.y", "EQ", 1, null))),
                Map.of("logic", "RULE", "rule", Map.of(
                        "leftPath", "$.input..x", "operator", "EQ", "rightLiteral", 1)),
                Map.of("logic", "RULE", "rule", Map.of(
                        "leftPath", "$.input.x", "operator", "UNKNOWN", "rightLiteral", 1)),
                Map.of("logic", "RULE", "rule", Map.of(
                        "leftPath", "$.input.x", "operator", "EQ", "rightLiteral", 1,
                        "rightPath", "$.input.y")),
                Map.of("logic", "RULE", "rule", Map.of(
                        "leftPath", "$.input.x", "operator", "MATCHES", "rightLiteral", "[private"))
        );
        for (int index = 0; index < malformedExpressions.size(); index++) {
            Object expression = malformedExpressions.get(index);
            assertSchema(() -> compiler().compile(document("bad-expression", "1",
                    embeddedIf("if", expression, node("then", NodeType.HALT), null))));
        }

        for (Object selector : List.of(
                Map.of("kind", "PATH", "value", "$.input..tier"),
                Map.of("kind", "LITERAL", "value", 7),
                Map.of("kind", "UNKNOWN", "value", "A"),
                Map.of("kind", "PATH", "value", "$.input.tier", "extra", true)
        )) {
            assertSchema(() -> compiler().compile(document("bad-selector", "1",
                    embeddedSwitch("switch", selector, Map.of("A", node("a", NodeType.HALT)), null))));
        }
    }

    @Test
    void rejectsRegexSyntaxUnsupportedRe2AndOversizedLiteralsAtCompileTimeWithoutLeaks() {
        for (Object regex : List.of("[private", "(a)\\1", "(?<=a)b", "a".repeat(1_025), 7)) {
            CompileException failure = assertThrows(CompileException.class, () -> compiler().compile(document(
                    "bad-regex", "1", embeddedIf("if",
                            rule("$.input.value", "MATCHES", regex, null),
                            node("then", NodeType.HALT), null))));

            assertEquals(ErrorCodes.COMPILE_SCHEMA, failure.code());
            assertEquals("Invalid embedded condition expression", failure.getMessage());
            assertFalse(failure.getMessage().contains("private"));
            assertFalse(failure.getMessage().contains("PatternSyntaxException"));
            assertFalse(failure.getMessage().contains("RE2"));
            assertFalse(failure.getMessage().contains("1025"));
        }
    }

    @ParameterizedTest(name = "rejects unsafe condition path: {0}")
    @MethodSource("unsafeExecutablePaths")
    void rejectsUnsafeLeftAndRightPathsAtCompileBoundary(String path) {
        assertSchema(() -> compiler().compile(document("bad-left", "1", embeddedIf(
                "if", rule(path, "EQ", 1, null), node("then", NodeType.HALT), null))));
        assertSchema(() -> compiler().compile(document("bad-right", "1", embeddedIf(
                "if", rule("$.input.value", "EQ", null, path), node("then", NodeType.HALT), null))));
    }

    @ParameterizedTest(name = "rejects unsafe switch path: {0}")
    @MethodSource("unsafeExecutablePaths")
    void rejectsUnsafeSwitchPathsAtCompileBoundary(String path) {
        assertSchema(() -> compiler().compile(document("bad-switch-path", "1", embeddedSwitch(
                "switch", selector("PATH", path), Map.of("A", node("a", NodeType.HALT)), null))));
    }

    private static Stream<String> unsafeExecutablePaths() {
        return Stream.of(
                "input.value",
                "$.input..value",
                "$.input.*",
                "$.input.items[?(@.name =~ /x/)]",
                "$.input.items[(@.length-1)]",
                "$.input.items[0,1]",
                "$.input.items[0:1]",
                "$.input.items[-1]",
                "$.input.items[01]",
                "$.input.items[١]",
                "$.input['value']"
        );
    }

    @Test
    void acceptsConservativePropertiesCanonicalIndexesAndSafeLargeIndexes() {
        assertDoesNotThrow(() -> compiler().compile(document("safe-path", "1", embeddedIf(
                "if", rule("$.input.order_1.items[0].name2", "EQ", null,
                        "$.vars.expected[999999999999999999999999]"),
                node("then", NodeType.HALT), null))));
    }

    @Test
    void preservesExactSwitchCasesAndLiteralAndHashesWhitespaceAndCaseExactly() {
        LinkedHashMap<String, NodeDefinition> cases = new LinkedHashMap<>();
        cases.put("A", node("plain", NodeType.HALT));
        cases.put(" A ", node("spaced", NodeType.HALT));
        CompiledChain exact = compiler().compile(document("exact-switch", "1",
                embeddedSwitch("switch", selector("LITERAL", " A "), cases, null)));
        CompiledChain changedLiteral = compiler().compile(document("exact-switch", "1",
                embeddedSwitch("switch", selector("LITERAL", "A"), cases, null)));
        LinkedHashMap<String, NodeDefinition> lowerCases = new LinkedHashMap<>();
        lowerCases.put("a", node("plain", NodeType.HALT));
        lowerCases.put(" A ", node("spaced", NodeType.HALT));
        CompiledChain changedCase = compiler().compile(document("exact-switch", "1",
                embeddedSwitch("switch", selector("LITERAL", " A "), lowerCases, null)));

        assertEquals(" A ", exact.root().switchSelector().value());
        assertEquals(List.of("A", " A "), List.copyOf(exact.root().cases().keySet()));
        assertNotEquals(exact.semanticHash(), changedLiteral.semanticHash());
        assertNotEquals(exact.semanticHash(), changedCase.semanticHash());
    }

    @Test
    void rejectsCyclicOrOverDeepRawExpressionConfigWithoutOverflow() {
        Map<String, Object> cycle = new LinkedHashMap<>();
        cycle.put("logic", "AND");
        cycle.put("children", List.of(cycle));
        assertSchema(() -> compiler().compile(document("cycle", "1",
                embeddedIf("if", cycle, node("then", NodeType.HALT), null))));

        Object deep = rule("$.input.x", "EQ", 1, null);
        for (int index = 0; index < 130; index++) {
            deep = Map.of("logic", "NOT", "children", List.of(deep));
        }
        Object overDeep = deep;
        assertSchema(() -> compiler().compile(document("deep", "1",
                embeddedIf("if", overDeep, node("then", NodeType.HALT), null))));
    }

    @Test
    void semanticHashIncludesTypedExpressionsAndSelectors() {
        DefaultRuntimeCompiler compiler = compiler();
        String base = compiler.compile(document("hash", "1",
                embeddedIf("if", rule("$.input.x", "EQ", 1, null), node("then", NodeType.HALT), null)))
                .semanticHash();
        String expressionChanged = compiler.compile(document("hash", "1",
                embeddedIf("if", rule("$.input.x", "EQ", 2, null), node("then", NodeType.HALT), null)))
                .semanticHash();
        String selectorPath = compiler.compile(document("switch-hash", "1",
                embeddedSwitch("switch", selector("PATH", "$.input.x"),
                        Map.of("A", node("a", NodeType.HALT)), null))).semanticHash();
        String selectorLiteral = compiler.compile(document("switch-hash", "1",
                embeddedSwitch("switch", selector("LITERAL", "A"),
                        Map.of("A", node("a", NodeType.HALT)), null))).semanticHash();

        assertNotEquals(base, expressionChanged);
        assertNotEquals(selectorPath, selectorLiteral);
    }

    private static DefaultRuntimeCompiler compiler() {
        return new DefaultRuntimeCompiler(registry(), (code, version) -> null);
    }

    private static Map<String, Object> expression(String logic, List<Object> children) {
        return Map.of("logic", logic, "children", children);
    }

    private static Map<String, Object> rule(String path, String operator, Object literal, String rightPath) {
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("leftPath", path);
        rule.put("operator", operator);
        if (rightPath == null) {
            rule.put("rightLiteral", literal);
        } else {
            rule.put("rightPath", rightPath);
        }
        return Map.of("logic", "RULE", "rule", rule);
    }

    private static Map<String, Object> selector(String kind, Object value) {
        return Map.of("kind", kind, "value", value);
    }

    private static NodeDefinition embeddedIf(
            String id,
            Object expression,
            NodeDefinition thenBranch,
            NodeDefinition elseBranch
    ) {
        return rawIf(id, null, Map.of("conditionExpression", expression), thenBranch, elseBranch);
    }

    private static NodeDefinition rawIf(
            String id,
            NodeDefinition condition,
            Map<String, Object> config,
            NodeDefinition thenBranch,
            NodeDefinition elseBranch
    ) {
        return new NodeDefinition(id, NodeType.IF, null, List.of(), null, condition, thenBranch, elseBranch,
                Map.of(), null, null, null, List.of(), null, null, config, null, null, null, null,
                null, null, null, Map.of(), Map.of(), null, null, null, null, Map.of(), null);
    }

    private static NodeDefinition embeddedSwitch(
            String id,
            Object selector,
            Map<String, NodeDefinition> cases,
            NodeDefinition defaultCase
    ) {
        return rawSwitch(id, null, Map.of("selector", selector), cases, defaultCase);
    }

    private static NodeDefinition rawWhile(
            String id,
            NodeDefinition condition,
            Map<String, Object> config,
            NodeDefinition body
    ) {
        return new NodeDefinition(id, NodeType.WHILE, null, List.of(), body, condition, null, null,
                Map.of(), null, null, null, List.of(), null, null, config, null, null, null, null,
                null, null, null, Map.of(), Map.of(), null, null, null, null, Map.of(), null);
    }

    private static NodeDefinition rawSwitch(
            String id,
            NodeDefinition componentSelector,
            Map<String, Object> config,
            Map<String, NodeDefinition> cases,
            NodeDefinition defaultCase
    ) {
        return new NodeDefinition(id, NodeType.SWITCH, null, List.of(), null, componentSelector, null, null,
                cases, defaultCase, null, null, List.of(), null, null, config, null, null, null, null,
                null, null, null, Map.of(), Map.of(), null, null, null, null, Map.of(), null);
    }

    private static void assertSchema(Runnable compilation) {
        CompileException failure = assertThrows(CompileException.class, compilation::run);
        assertEquals(ErrorCodes.COMPILE_SCHEMA, failure.code());
        assertTrue(failure.report().hasErrors());
    }
}
