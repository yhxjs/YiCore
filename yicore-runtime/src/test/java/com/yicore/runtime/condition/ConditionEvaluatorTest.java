/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.condition;

import com.yicore.runtime.context.ContextSnapshot;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.error.RuntimeFailure;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConditionEvaluatorTest {
    private final ConditionEvaluator evaluator = new ConditionEvaluator();

    @ParameterizedTest(name = "{0}")
    @MethodSource("successfulOperators")
    void evaluatesEveryOperatorSuccessfully(String name, ConditionRule rule, Map<String, Object> values) {
        assertTrue(evaluator.evaluate(ConditionExpression.rule(rule), context(values)));
    }

    private static Stream<Arguments> successfulOperators() {
        return Stream.of(
                success("EQ", "$.input.value", ComparisonOperator.EQ, 1L, null, Map.of("value", 1)),
                success("EQ null", "$.input.value", ComparisonOperator.EQ, null, null,
                        nullableMap("value", null)),
                success("NE", "$.input.value", ComparisonOperator.NE, "other", null, Map.of("value", "actual")),
                success("GT", "$.input.value", ComparisonOperator.GT, 2, null, Map.of("value", 3)),
                success("GE", "$.input.value", ComparisonOperator.GE, 3, null, Map.of("value", 3)),
                success("LT", "$.input.value", ComparisonOperator.LT, 4, null, Map.of("value", 3)),
                success("LE", "$.input.value", ComparisonOperator.LE, 3, null, Map.of("value", 3)),
                success("IN", "$.input.value", ComparisonOperator.IN, List.of("a", "b"), null,
                        Map.of("value", "b")),
                success("NOT_IN", "$.input.value", ComparisonOperator.NOT_IN, List.of("a", "b"), null,
                        Map.of("value", "c")),
                success("CONTAINS string", "$.input.value", ComparisonOperator.CONTAINS, "core", null,
                        Map.of("value", "yicore")),
                success("CONTAINS list", "$.input.value", ComparisonOperator.CONTAINS, 1L, null,
                        Map.of("value", List.of(1, 2))),
                success("CONTAINS map key", "$.input.value", ComparisonOperator.CONTAINS, "key", null,
                        Map.of("value", Map.of("key", 7))),
                success("STARTS_WITH", "$.input.value", ComparisonOperator.STARTS_WITH, "yi", null,
                        Map.of("value", "yicore")),
                success("ENDS_WITH", "$.input.value", ComparisonOperator.ENDS_WITH, "core", null,
                        Map.of("value", "yicore")),
                success("IS_NULL", "$.input.value", ComparisonOperator.IS_NULL, null, null,
                        nullableMap("value", null)),
                success("NOT_NULL", "$.input.value", ComparisonOperator.NOT_NULL, null, null,
                        Map.of("value", true)),
                success("EMPTY string", "$.input.value", ComparisonOperator.EMPTY, null, null,
                        Map.of("value", "")),
                success("EMPTY list", "$.input.value", ComparisonOperator.EMPTY, null, null,
                        Map.of("value", List.of())),
                success("EMPTY map", "$.input.value", ComparisonOperator.EMPTY, null, null,
                        Map.of("value", Map.of())),
                success("NOT_EMPTY", "$.input.value", ComparisonOperator.NOT_EMPTY, null, null,
                        Map.of("value", List.of("x"))),
                success("MATCHES", "$.input.value", ComparisonOperator.MATCHES, "yi(core)?", null,
                        Map.of("value", "yicore")),
                success("explicit right path", "$.input.left", ComparisonOperator.EQ, null, "$.input.right",
                        Map.of("left", 7, "right", 7))
        );
    }

    private static Arguments success(
            String name,
            String leftPath,
            ComparisonOperator operator,
            Object literal,
            String rightPath,
            Map<String, Object> input
    ) {
        return Arguments.of(name, new ConditionRule(leftPath, operator, literal, rightPath), input);
    }

    @Test
    void comparesAllFiniteNumberTypesThroughBigDecimal() {
        Map<String, Object> input = Map.of(
                "byteValue", (byte) 1,
                "shortValue", (short) 1,
                "intValue", 1,
                "longValue", 1L,
                "bigInteger", BigInteger.ONE,
                "floatValue", 1.0f,
                "doubleValue", 1.0d,
                "decimalValue", new BigDecimal("1.00"),
                "ordered", new BigDecimal("1.0000000000000000001")
        );
        for (String path : List.of("byteValue", "shortValue", "intValue", "longValue", "bigInteger",
                "floatValue", "doubleValue", "decimalValue")) {
            assertTrue(evaluator.evaluate(ConditionExpression.rule(new ConditionRule(
                    "$.input." + path, ComparisonOperator.EQ, new BigDecimal("1.000"), null)), context(input)));
        }
        assertTrue(evaluator.evaluate(ConditionExpression.rule(new ConditionRule(
                "$.input.ordered", ComparisonOperator.GT, BigDecimal.ONE, null)), context(input)));
    }

    @Test
    void resolvesNestedJsonPathsAndListIndexesAgainstPlainSnapshot() {
        Map<String, Object> input = Map.of("orders", List.of(
                Map.of("id", 7, "tags", List.of("new", "paid")),
                Map.of("id", 9)
        ));

        assertTrue(evaluator.evaluate(ConditionExpression.rule(new ConditionRule(
                "$.input.orders[0].tags[1]", ComparisonOperator.EQ, "paid", null)), context(input)));
        assertTrue(evaluator.evaluate(ConditionExpression.rule(new ConditionRule(
                "$.input.orders[1].id", ComparisonOperator.EQ, 9L, null)), context(input)));
    }

    @ParameterizedTest(name = "rejects unsafe path: {0}")
    @MethodSource("unsafeExecutablePaths")
    void directEvaluatorRejectsUnsafeExecutablePathsWithStableFailure(String path) {
        assertStableConditionFailure(() -> evaluator.evaluate(ConditionExpression.rule(new ConditionRule(
                path, ComparisonOperator.EQ, 1, null)), context(Map.of("value", 1))));
        assertStableConditionFailure(() -> evaluator.evaluate(ConditionExpression.rule(new ConditionRule(
                "$.input.value", ComparisonOperator.EQ, null, path)), context(Map.of("value", 1))));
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
    void resolvesConservativePropertyAndCanonicalIndexPathsDirectly() {
        Map<String, Object> input = Map.of("order_1", Map.of(
                "items", List.of(Map.of("name2", "paid"))
        ));

        assertTrue(evaluator.evaluate(ConditionExpression.rule(new ConditionRule(
                "$.input.order_1.items[0].name2", ComparisonOperator.EQ, "paid", null)), context(input)));
        assertTrue(evaluator.evaluate(ConditionExpression.rule(new ConditionRule(
                "$.input.order_1.items[999999999999999999999999].name2",
                ComparisonOperator.IS_NULL, null, null)), context(input)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("nullSemantics")
    void appliesExplicitNullSemantics(String name, ComparisonOperator operator, Object right, boolean expected) {
        assertEquals(expected, evaluator.evaluate(ConditionExpression.rule(new ConditionRule(
                "$.input.value", operator, right, null)), context(nullableMap("value", null))));
    }

    private static Stream<Arguments> nullSemantics() {
        return Stream.of(
                Arguments.of("null EQ null", ComparisonOperator.EQ, null, true),
                Arguments.of("null NE value", ComparisonOperator.NE, "x", true),
                Arguments.of("null NE null", ComparisonOperator.NE, null, false),
                Arguments.of("null IS_NULL", ComparisonOperator.IS_NULL, null, true),
                Arguments.of("null NOT_NULL", ComparisonOperator.NOT_NULL, null, false),
                Arguments.of("null EMPTY", ComparisonOperator.EMPTY, null, true),
                Arguments.of("null NOT_EMPTY", ComparisonOperator.NOT_EMPTY, null, false),
                Arguments.of("null GT", ComparisonOperator.GT, 1, false),
                Arguments.of("null GE", ComparisonOperator.GE, 1, false),
                Arguments.of("null LT", ComparisonOperator.LT, 1, false),
                Arguments.of("null LE", ComparisonOperator.LE, 1, false)
        );
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("nullFalseOperators")
    void nullProducesFalseForNonEqualityBinaryOperators(
            String name,
            ComparisonOperator operator,
            Object right
    ) {
        assertFalse(evaluator.evaluate(ConditionExpression.rule(new ConditionRule(
                "$.input.value", operator, right, null)), context(nullableMap("value", null))));
    }

    private static Stream<Arguments> nullFalseOperators() {
        return Stream.of(
                Arguments.of("null GT", ComparisonOperator.GT, 1),
                Arguments.of("null GE", ComparisonOperator.GE, 1),
                Arguments.of("null LT", ComparisonOperator.LT, 1),
                Arguments.of("null LE", ComparisonOperator.LE, 1),
                Arguments.of("null IN", ComparisonOperator.IN, List.of("x")),
                Arguments.of("null CONTAINS", ComparisonOperator.CONTAINS, "x"),
                Arguments.of("null STARTS_WITH", ComparisonOperator.STARTS_WITH, "x"),
                Arguments.of("null ENDS_WITH", ComparisonOperator.ENDS_WITH, "x"),
                Arguments.of("null MATCHES", ComparisonOperator.MATCHES, ".*")
        );
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("completeUnknownTruthTable")
    void appliesCompleteNullAndMissingTruthTable(
            String name,
            ComparisonOperator operator,
            OperandState leftState,
            Object leftValue,
            OperandState rightState,
            Object rightValue,
            boolean expected
    ) {
        Map<String, Object> input = new LinkedHashMap<>();
        putOperand(input, "left", leftState, leftValue);
        putOperand(input, "right", rightState, rightValue);
        String rightPath = isUnary(operator) ? null : "$.input.right";

        assertEquals(expected, evaluator.evaluate(ConditionExpression.rule(new ConditionRule(
                "$.input.left", operator, null, rightPath)), context(input)));
    }

    private static Stream<Arguments> completeUnknownTruthTable() {
        Stream.Builder<Arguments> cases = Stream.builder();
        for (OperandState state : List.of(OperandState.MISSING, OperandState.NULL)) {
            cases.add(truth("IS_NULL " + state, ComparisonOperator.IS_NULL,
                    state, null, OperandState.MISSING, null, true));
            cases.add(truth("NOT_NULL " + state, ComparisonOperator.NOT_NULL,
                    state, null, OperandState.MISSING, null, false));
            cases.add(truth("EMPTY " + state, ComparisonOperator.EMPTY,
                    state, null, OperandState.MISSING, null, true));
            cases.add(truth("NOT_EMPTY " + state, ComparisonOperator.NOT_EMPTY,
                    state, null, OperandState.MISSING, null, false));
        }
        for (OperandState left : List.of(OperandState.MISSING, OperandState.NULL)) {
            for (OperandState right : List.of(OperandState.MISSING, OperandState.NULL)) {
                cases.add(truth("EQ " + left + "/" + right, ComparisonOperator.EQ,
                        left, null, right, null, true));
                cases.add(truth("NE " + left + "/" + right, ComparisonOperator.NE,
                        left, null, right, null, false));
            }
        }
        cases.add(truth("EQ null/value", ComparisonOperator.EQ,
                OperandState.NULL, null, OperandState.VALUE, "x", false));
        cases.add(truth("NE null/value", ComparisonOperator.NE,
                OperandState.NULL, null, OperandState.VALUE, "x", true));
        cases.add(truth("EQ value/missing", ComparisonOperator.EQ,
                OperandState.VALUE, "x", OperandState.MISSING, null, false));
        cases.add(truth("NE value/missing", ComparisonOperator.NE,
                OperandState.VALUE, "x", OperandState.MISSING, null, true));

        for (ComparisonOperator operator : List.of(
                ComparisonOperator.GT, ComparisonOperator.GE, ComparisonOperator.LT, ComparisonOperator.LE,
                ComparisonOperator.IN, ComparisonOperator.NOT_IN, ComparisonOperator.CONTAINS,
                ComparisonOperator.STARTS_WITH, ComparisonOperator.ENDS_WITH, ComparisonOperator.MATCHES
        )) {
            Object validLeft = validLeft(operator);
            Object validRight = validRight(operator);
            for (OperandState unknown : List.of(OperandState.MISSING, OperandState.NULL)) {
                cases.add(truth(operator + " left " + unknown, operator,
                        unknown, null, OperandState.VALUE, validRight, false));
                cases.add(truth(operator + " right " + unknown, operator,
                        OperandState.VALUE, validLeft, unknown, null, false));
            }
        }
        return cases.build();
    }

    @ParameterizedTest(name = "normal negative: {0}")
    @MethodSource("normalNegativeTruthTable")
    void returnsFalseForEveryOperatorsNormalNegativeCase(
            ComparisonOperator operator,
            Object left,
            Object right
    ) {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("left", left);
        if (!isUnary(operator)) {
            input.put("right", right);
        }
        assertFalse(evaluator.evaluate(ConditionExpression.rule(new ConditionRule(
                "$.input.left", operator, null, isUnary(operator) ? null : "$.input.right")), context(input)));
    }

    private static Stream<Arguments> normalNegativeTruthTable() {
        return Stream.of(
                Arguments.of(ComparisonOperator.EQ, "a", "b"),
                Arguments.of(ComparisonOperator.NE, "a", "a"),
                Arguments.of(ComparisonOperator.GT, 1, 2),
                Arguments.of(ComparisonOperator.GE, 1, 2),
                Arguments.of(ComparisonOperator.LT, 2, 1),
                Arguments.of(ComparisonOperator.LE, 2, 1),
                Arguments.of(ComparisonOperator.IN, "a", List.of("b")),
                Arguments.of(ComparisonOperator.NOT_IN, "a", List.of("a")),
                Arguments.of(ComparisonOperator.CONTAINS, "yicore", "other"),
                Arguments.of(ComparisonOperator.STARTS_WITH, "yicore", "core"),
                Arguments.of(ComparisonOperator.ENDS_WITH, "yicore", "yi"),
                Arguments.of(ComparisonOperator.IS_NULL, "value", null),
                Arguments.of(ComparisonOperator.NOT_NULL, null, null),
                Arguments.of(ComparisonOperator.EMPTY, "value", null),
                Arguments.of(ComparisonOperator.NOT_EMPTY, "", null),
                Arguments.of(ComparisonOperator.MATCHES, "yicore", "other")
        );
    }

    private static Arguments truth(
            String name,
            ComparisonOperator operator,
            OperandState leftState,
            Object leftValue,
            OperandState rightState,
            Object rightValue,
            boolean expected
    ) {
        return Arguments.of(name, operator, leftState, leftValue, rightState, rightValue, expected);
    }

    private static Object validLeft(ComparisonOperator operator) {
        return switch (operator) {
            case GT, GE, LT, LE -> 2;
            case IN, NOT_IN, STARTS_WITH, ENDS_WITH, MATCHES -> "value";
            case CONTAINS -> "value";
            default -> throw new IllegalArgumentException("Not a required binary operator");
        };
    }

    private static Object validRight(ComparisonOperator operator) {
        return switch (operator) {
            case GT, GE, LT, LE -> 1;
            case IN, NOT_IN -> List.of("value");
            case CONTAINS, STARTS_WITH, ENDS_WITH -> "value";
            case MATCHES -> ".*";
            default -> throw new IllegalArgumentException("Not a required binary operator");
        };
    }

    private static boolean isUnary(ComparisonOperator operator) {
        return operator == ComparisonOperator.IS_NULL
                || operator == ComparisonOperator.NOT_NULL
                || operator == ComparisonOperator.EMPTY
                || operator == ComparisonOperator.NOT_EMPTY;
    }

    private static void putOperand(Map<String, Object> input, String name, OperandState state, Object value) {
        if (state != OperandState.MISSING) {
            input.put(name, state == OperandState.NULL ? null : value);
        }
    }

    private enum OperandState {
        MISSING,
        NULL,
        VALUE
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("typeMismatches")
    void mapsTypeMismatchesToStableConditionFailure(String name, ConditionRule rule, Map<String, Object> input) {
        RuntimeFailure failure = assertThrows(RuntimeFailure.class,
                () -> evaluator.evaluate(ConditionExpression.rule(rule), context(input)));

        assertEquals(ErrorCodes.RUNTIME_CONDITION, failure.code());
        assertEquals("Condition evaluation failed", failure.getMessage());
        assertFalse(failure.getMessage().contains("java.lang"));
    }

    private static Stream<Arguments> typeMismatches() {
        return Stream.of(
                Arguments.of("order strings", new ConditionRule(
                        "$.input.value", ComparisonOperator.GT, "a", null), Map.of("value", "b")),
                Arguments.of("IN right scalar", new ConditionRule(
                        "$.input.value", ComparisonOperator.IN, "a", null), Map.of("value", "a")),
                Arguments.of("CONTAINS scalar left", new ConditionRule(
                        "$.input.value", ComparisonOperator.CONTAINS, 1, null), Map.of("value", 1)),
                Arguments.of("STARTS number", new ConditionRule(
                        "$.input.value", ComparisonOperator.STARTS_WITH, "1", null), Map.of("value", 10)),
                Arguments.of("MATCHES list", new ConditionRule(
                        "$.input.value", ComparisonOperator.MATCHES, ".*", null), Map.of("value", List.of("x"))),
                Arguments.of("EMPTY number", new ConditionRule(
                        "$.input.value", ComparisonOperator.EMPTY, null, null), Map.of("value", 0))
        );
    }

    @Test
    void sanitizesInvalidJsonPathAndRegexFailures() {
        List<ConditionRule> invalid = List.of(
                new ConditionRule("$[", ComparisonOperator.EQ, 1, null),
                new ConditionRule("$.input.items[?(@.x >)]", ComparisonOperator.EQ, 1, null),
                new ConditionRule("$.input.value", ComparisonOperator.MATCHES, "[secret", null),
                new ConditionRule("$.input.value", ComparisonOperator.MATCHES, "a".repeat(1_025), null)
        );

        for (ConditionRule rule : invalid) {
            RuntimeFailure failure = assertThrows(RuntimeFailure.class,
                    () -> evaluator.evaluate(ConditionExpression.rule(rule), context(Map.of("value", "secret"))));
            assertEquals(ErrorCodes.RUNTIME_CONDITION, failure.code());
            assertEquals("Condition evaluation failed", failure.getMessage());
            assertFalse(failure.getMessage().contains("secret"));
            assertFalse(failure.getMessage().contains("PatternSyntaxException"));
            assertFalse(failure.getMessage().contains("InvalidPathException"));
        }
    }

    @Test
    void matchesHandlesAdversarialPatternsAndFiveThousandCharacterInputWithoutEscapingErrors() {
        String adversarialInput = "a".repeat(5_000) + "!";

        for (String regex : List.of("(a|aa)+$", "(a+)+$")) {
            assertFalse(assertDoesNotThrow(() -> evaluator.evaluate(ConditionExpression.rule(new ConditionRule(
                    "$.input.value", ComparisonOperator.MATCHES, regex, null)),
                    context(Map.of("value", adversarialInput)))));
        }
    }

    @Test
    void matchesMapsUnsupportedAndOversizedPatternsAndInputsToStableConditionFailure() {
        List<ConditionRule> invalid = List.of(
                new ConditionRule("$.input.value", ComparisonOperator.MATCHES, "(a)\\1", null),
                new ConditionRule("$.input.value", ComparisonOperator.MATCHES, "(?<=a)b", null),
                new ConditionRule("$.input.value", ComparisonOperator.MATCHES, "[private", null),
                new ConditionRule("$.input.value", ComparisonOperator.MATCHES, "a".repeat(1_025), null)
        );

        for (ConditionRule rule : invalid) {
            assertStableConditionFailure(() -> evaluator.evaluate(
                    ConditionExpression.rule(rule), context(Map.of("value", "private"))));
        }
        assertStableConditionFailure(() -> evaluator.evaluate(ConditionExpression.rule(new ConditionRule(
                        "$.input.value", ComparisonOperator.MATCHES, ".*", null)),
                context(Map.of("value", "a".repeat(65_537)))));
    }

    @Test
    void shortCircuitsAndOrAndEvaluatesNotExactlyOnce() {
        AtomicInteger calls = new AtomicInteger();
        Function<ConditionRule, Boolean> spy = rule -> {
            calls.incrementAndGet();
            return Boolean.TRUE.equals(rule.rightLiteral());
        };
        ConditionEvaluator spied = new ConditionEvaluator(spy);
        ConditionExpression trueRule = ConditionExpression.rule(new ConditionRule(
                "$.input.value", ComparisonOperator.EQ, true, null));
        ConditionExpression falseRule = ConditionExpression.rule(new ConditionRule(
                "$.input.value", ComparisonOperator.EQ, false, null));

        assertFalse(spied.evaluate(ConditionExpression.and(List.of(falseRule, trueRule)),
                context(Map.of("value", true))));
        assertEquals(1, calls.get());

        assertTrue(spied.evaluate(ConditionExpression.or(List.of(trueRule, falseRule)),
                context(Map.of("value", true))));
        assertEquals(2, calls.get());

        assertFalse(spied.evaluate(ConditionExpression.not(trueRule), context(Map.of("value", true))));
        assertEquals(3, calls.get());
    }

    @Test
    void modelIsDeeplyImmutableAndRejectsMalformedOrUnsafeShape() {
        List<ConditionExpression> mutableChildren = new ArrayList<>();
        List<Object> mutableLiteral = new ArrayList<>(List.of("a"));
        ConditionExpression nested = ConditionExpression.rule(new ConditionRule(
                "$.input.value", ComparisonOperator.IN, mutableLiteral, null));
        mutableChildren.add(nested);
        ConditionExpression expression = ConditionExpression.and(mutableChildren);
        mutableChildren.clear();
        mutableLiteral.add("late");

        assertEquals(1, expression.children().size());
        assertEquals(List.of("a"), expression.children().getFirst().rule().rightLiteral());
        assertThrows(UnsupportedOperationException.class, expression.children()::clear);
        assertThrows(UnsupportedOperationException.class,
                () -> ((List<Object>) expression.children().getFirst().rule().rightLiteral()).add("b"));
        assertThrows(IllegalArgumentException.class, () -> ConditionExpression.and(List.of()));
        assertThrows(IllegalArgumentException.class, () -> ConditionExpression.not(List.of(nested, nested)));
        assertThrows(IllegalArgumentException.class, () -> new ConditionRule(
                "$.input.value", ComparisonOperator.EQ, 1, "$.input.other"));
        assertThrows(IllegalArgumentException.class, () -> new ConditionRule(
                "$.input.value", ComparisonOperator.IS_NULL, 1, null));
        assertThrows(IllegalArgumentException.class, () -> {
            List<Object> cycle = new ArrayList<>();
            cycle.add(cycle);
            new ConditionRule("$.input.value", ComparisonOperator.EQ, cycle, null);
        });
    }

    private static void assertStableConditionFailure(Runnable evaluation) {
        RuntimeFailure failure = assertThrows(RuntimeFailure.class, evaluation::run);
        assertEquals(ErrorCodes.RUNTIME_CONDITION, failure.code());
        assertEquals("Condition evaluation failed", failure.getMessage());
        assertFalse(failure.getMessage().contains("private"));
        assertFalse(failure.getMessage().contains("java."));
    }

    private static ContextSnapshot context(Map<String, Object> input) {
        return new ContextSnapshot(Map.of(
                "input", input,
                "vars", Map.of(),
                "output", Map.of(),
                "meta", Map.of()
        ));
    }

    private static Map<String, Object> nullableMap(String key, Object value) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put(key, value);
        return map;
    }
}
