/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.context;

import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.error.RuntimeFailure;
import com.yicore.runtime.ir.MergePolicy;
import com.yicore.runtime.ir.VariableDefinition;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ContextMergerTest {

    @Test
    void rejectsDuplicateWritesByDefaultWithStableRuntimeError() {
        DefaultExecutionContext parent = context();

        RuntimeFailure error = assertThrows(RuntimeFailure.class, () -> ContextMerger.merge(
                parent,
                List.of(patch("second", 1, "vars.total", 2), patch("first", 0, "vars.total", 1)),
                List.of(),
                ContextMergeStrategyRegistry.empty()
        ));

        assertEquals(ErrorCodes.RUNTIME_WRITE_CONFLICT, error.code());
        assertEquals("Conflicting branch writes for path 'vars.total'", error.getMessage());
        assertFalse(parent.contains("vars.total"));
    }

    @Test
    void mergesSingleWritesInBranchIndexOrderRegardlessOfPatchInputOrder() {
        DefaultExecutionContext parent = context();
        List<String> applied = new ArrayList<>();
        ContextMergeStrategy strategy = (path, values) -> {
            applied.addAll(values.stream().map(BranchValue::branchNodeId).toList());
            return values.getFirst().value();
        };

        ContextMerger.merge(
                parent,
                List.of(patch("third", 2, "vars.value", "C"), patch("first", 0, "vars.value", "A"),
                        patch("second", 1, "vars.value", "B")),
                List.of(variable("vars.value", MergePolicy.CUSTOM, "ordered")),
                ContextMergeStrategyRegistry.of(Map.of("ordered", strategy))
        );

        assertEquals(List.of("first", "second", "third"), applied);
        assertEquals("A", parent.get("vars.value"));
    }

    @Test
    void firstAndLastUseBranchIndexRatherThanPatchInputOrder() {
        DefaultExecutionContext firstParent = context();
        DefaultExecutionContext lastParent = context();
        List<ContextPatch> reversePatches = List.of(
                patch("third", 2, "vars.choice", "C"),
                patch("second", 1, "vars.choice", "B"),
                patch("first", 0, "vars.choice", "A")
        );

        ContextMerger.merge(firstParent, reversePatches,
                List.of(variable("vars.choice", MergePolicy.FIRST, null)), ContextMergeStrategyRegistry.empty());
        ContextMerger.merge(lastParent, reversePatches,
                List.of(variable("vars.choice", MergePolicy.LAST, null)), ContextMergeStrategyRegistry.empty());

        assertEquals("A", firstParent.get("vars.choice"));
        assertEquals("C", lastParent.get("vars.choice"));
    }

    @Test
    void listPreservesDeterministicBranchIndexOrderAndNullValues() {
        DefaultExecutionContext parent = context();
        Map<String, Object> nullWrite = new LinkedHashMap<>();
        nullWrite.put("output.items", null);

        ContextMerger.merge(
                parent,
                List.of(new ContextPatch("second", 1, nullWrite), patch("first", 0, "output.items", "A")),
                List.of(variable("output.items", MergePolicy.LIST, null)),
                ContextMergeStrategyRegistry.empty()
        );

        assertEquals(java.util.Arrays.asList("A", null), parent.get("output.items"));
    }

    @Test
    void sumAcceptsMixedNumberTypesAndReturnsBigDecimal() {
        DefaultExecutionContext parent = context();

        ContextMerger.merge(
                parent,
                List.of(
                        patch("third", 2, "vars.total", new BigDecimal("3.75")),
                        patch("first", 0, "vars.total", 1),
                        patch("second", 1, "vars.total", 2L)
                ),
                List.of(variable("vars.total", MergePolicy.SUM, null)),
                ContextMergeStrategyRegistry.empty()
        );

        assertEquals(new BigDecimal("6.75"), parent.get("vars.total"));
    }

    @Test
    void sumRejectsNonNumberWithoutPartiallyMutatingParent() {
        DefaultExecutionContext parent = context();

        RuntimeFailure error = assertThrows(RuntimeFailure.class, () -> ContextMerger.merge(
                parent,
                List.of(
                        new ContextPatch("first", 0, Map.of("output.ok", true, "vars.total", 1)),
                        new ContextPatch("second", 1, Map.of("vars.total", "not-a-number"))
                ),
                List.of(variable("vars.total", MergePolicy.SUM, null)),
                ContextMergeStrategyRegistry.empty()
        ));

        assertEquals(ErrorCodes.RUNTIME_WRITE_CONFLICT, error.code());
        assertFalse(parent.contains("output.ok"));
        assertFalse(parent.contains("vars.total"));
    }

    @ParameterizedTest
    @EnumSource(value = MergePolicy.class, names = {"MIN", "MAX"})
    void minAndMaxRejectIncomparableMixedTypes(MergePolicy policy) {
        RuntimeFailure error = assertThrows(RuntimeFailure.class, () -> ContextMerger.merge(
                context(),
                List.of(patch("first", 0, "vars.value", 1), patch("second", 1, "vars.value", "2")),
                List.of(variable("vars.value", policy, null)),
                ContextMergeStrategyRegistry.empty()
        ));

        assertEquals(ErrorCodes.RUNTIME_WRITE_CONFLICT, error.code());
    }

    @Test
    void minAndMaxCompareNumbersWithoutLosingWinningNumberValue() {
        DefaultExecutionContext minParent = context();
        DefaultExecutionContext maxParent = context();
        List<ContextPatch> patches = List.of(
                patch("first", 0, "vars.value", 2L),
                patch("second", 1, "vars.value", new BigDecimal("1.5")),
                patch("third", 2, "vars.value", 3)
        );

        ContextMerger.merge(minParent, patches,
                List.of(variable("vars.value", MergePolicy.MIN, null)), ContextMergeStrategyRegistry.empty());
        ContextMerger.merge(maxParent, patches,
                List.of(variable("vars.value", MergePolicy.MAX, null)), ContextMergeStrategyRegistry.empty());

        assertEquals(new BigDecimal("1.5"), minParent.get("vars.value"));
        assertEquals(3, maxParent.get("vars.value"));
    }

    @Test
    void customStrategyReceivesOrderedBranchMetadata() {
        DefaultExecutionContext parent = context();
        ContextMergeStrategy strategy = (path, values) -> Map.of(
                "path", path,
                "branches", values.stream().map(value -> value.branchIndex() + ":" + value.branchNodeId()).toList(),
                "joined", values.stream().map(BranchValue::value).map(Object::toString).reduce((a, b) -> a + b).orElse("")
        );

        ContextMerger.merge(
                parent,
                List.of(patch("right", 1, "vars.code", "B"), patch("left", 0, "vars.code", "A")),
                List.of(variable("vars.code", MergePolicy.CUSTOM, "join")),
                ContextMergeStrategyRegistry.of(Map.of("join", strategy))
        );

        assertEquals("vars.code", parent.get("vars.code.path"));
        assertEquals(List.of("0:left", "1:right"), parent.get("vars.code.branches"));
        assertEquals("AB", parent.get("vars.code.joined"));
    }

    @Test
    void missingCustomStrategyFailsWithStableRuntimeError() {
        RuntimeFailure error = assertThrows(RuntimeFailure.class, () -> ContextMerger.merge(
                context(),
                List.of(patch("first", 0, "vars.value", "A"), patch("second", 1, "vars.value", "B")),
                List.of(variable("vars.value", MergePolicy.CUSTOM, "missing")),
                ContextMergeStrategyRegistry.empty()
        ));

        assertEquals(ErrorCodes.RUNTIME_WRITE_CONFLICT, error.code());
        assertEquals("Custom merge strategy 'missing' is not registered for path 'vars.value'", error.getMessage());
    }

    @Test
    void mergedValueDoesNotAliasPatchOrCustomStrategyData() {
        DefaultExecutionContext parent = context();
        LinkedHashMap<String, Object> strategyItem = new LinkedHashMap<>(Map.of("id", 1));
        List<Object> strategyResult = new ArrayList<>(List.of(strategyItem));
        ContextMergeStrategy strategy = (path, values) -> strategyResult;

        ContextMerger.merge(
                parent,
                List.of(patch("first", 0, "vars.items", List.of(1)), patch("second", 1, "vars.items", List.of(2))),
                List.of(variable("vars.items", MergePolicy.CUSTOM, "alias")),
                ContextMergeStrategyRegistry.of(Map.of("alias", strategy))
        );
        strategyResult.add(Map.of("id", 2));
        strategyItem.put("id", 2);
        @SuppressWarnings("unchecked")
        List<Object> merged = (List<Object>) parent.get("vars.items");

        assertEquals(1, merged.size());
        assertEquals(1, ((Map<?, ?>) merged.getFirst()).get("id"));
        assertNotSame(strategyResult, merged);
        assertThrows(UnsupportedOperationException.class, () -> merged.add(Map.of("id", 3)));
    }

    @Test
    void rejectsPatchWritesOutsideVarsAndOutput() {
        RuntimeFailure error = assertThrows(RuntimeFailure.class, () -> ContextMerger.merge(
                context(),
                List.of(patch("first", 0, "input.order.id", 7)),
                List.of(),
                ContextMergeStrategyRegistry.empty()
        ));

        assertEquals(ErrorCodes.RUNTIME_WRITE_CONFLICT, error.code());
    }

    @Test
    void rejectsAncestorDescendantWritesAtomicallyWithStableRuntimeError() {
        DefaultExecutionContext parent = new DefaultExecutionContext(
                Map.of(),
                Map.of("existing", Map.of("id", 7)),
                Map.of()
        );
        ContextSnapshot before = parent.snapshot();

        RuntimeFailure error = assertThrows(RuntimeFailure.class, () -> ContextMerger.merge(
                parent,
                List.of(
                        new ContextPatch("first", 0, Map.of("output.ok", true, "vars.order", 1)),
                        patch("second", 1, "vars.order.id", 2)
                ),
                List.of(),
                ContextMergeStrategyRegistry.empty()
        ));

        assertEquals(ErrorCodes.RUNTIME_WRITE_CONFLICT, error.code());
        assertEquals("Conflicting branch write paths 'vars.order' and 'vars.order.id'", error.getMessage());
        assertFalse(parent.contains("output.ok"));
        assertFalse(parent.contains("vars.order"));
        assertEquals(before.get("vars.existing"), parent.get("vars.existing"));
    }

    @Test
    void rejectsAliasedArrayWritePathsWithStableErrorWithoutMutation() {
        DefaultExecutionContext parent = new DefaultExecutionContext(
                Map.of(),
                Map.of("items", List.of(Map.of("id", 0), Map.of("id", 1))),
                Map.of()
        );

        RuntimeFailure error = assertThrows(RuntimeFailure.class, () -> ContextMerger.merge(
                parent,
                List.of(
                        patch("first", 0, "vars.items.01.id", 2),
                        patch("second", 1, "vars.items.1", 9)
                ),
                List.of(),
                ContextMergeStrategyRegistry.empty()
        ));

        assertEquals(ErrorCodes.RUNTIME_WRITE_CONFLICT, error.code());
        assertEquals("Invalid branch write path 'vars.items.01.id'", error.getMessage());
        assertEquals(1, parent.get("vars.items.1.id"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"٠١", "١", "०१", "१", "０１", "１", "١1", "1١"})
    void rejectsUnicodeAndMixedArrayIndexesWithStableErrorWithoutMutation(String index) {
        DefaultExecutionContext parent = new DefaultExecutionContext(
                Map.of(),
                Map.of("items", List.of(Map.of("id", 0), Map.of("id", 1))),
                Map.of()
        );
        ContextSnapshot before = parent.snapshot();
        String invalidPath = "vars.items." + index + ".id";

        RuntimeFailure error = assertThrows(RuntimeFailure.class, () -> ContextMerger.merge(
                parent,
                List.of(
                        new ContextPatch("first", 0, Map.of("output.ok", true, invalidPath, 2)),
                        patch("second", 1, "vars.items.1", 9)
                ),
                List.of(),
                ContextMergeStrategyRegistry.empty()
        ));

        assertEquals(ErrorCodes.RUNTIME_WRITE_CONFLICT, error.code());
        assertEquals("Invalid branch write path '" + invalidPath + "'", error.getMessage());
        assertEquals(before.get("vars.items"), parent.get("vars.items"));
        assertFalse(parent.contains("output.ok"));
    }

    @Test
    void acceptsUnicodeDecimalDigitMapKeyDuringMerge() {
        DefaultExecutionContext parent = new DefaultExecutionContext(
                Map.of(),
                Map.of("items", Map.of("٠١", Map.of("id", 1))),
                Map.of()
        );

        ContextMerger.merge(
                parent,
                List.of(patch("first", 0, "vars.items.٠١.id", 2)),
                List.of(),
                ContextMergeStrategyRegistry.empty()
        );

        assertEquals(2, parent.get("vars.items.٠١.id"));
    }

    @Test
    void mapsTooLargeArrayIndexToStableErrorWithoutMutation() {
        DefaultExecutionContext parent = new DefaultExecutionContext(
                Map.of(),
                Map.of("items", List.of(Map.of("id", 1))),
                Map.of()
        );
        String hugeIndex = "999999999999999999999999999999999999999999999999999999999999999999";

        RuntimeFailure error = assertThrows(RuntimeFailure.class, () -> ContextMerger.merge(
                parent,
                List.of(new ContextPatch("first", 0, Map.of(
                        "output.ok", true,
                        "vars.items." + hugeIndex + ".id", 2
                ))),
                List.of(),
                ContextMergeStrategyRegistry.empty()
        ));

        assertEquals(ErrorCodes.RUNTIME_WRITE_CONFLICT, error.code());
        assertEquals("Invalid branch write path 'vars.items." + hugeIndex + ".id'", error.getMessage());
        assertEquals(1, parent.get("vars.items.0.id"));
        assertFalse(parent.contains("output.ok"));
    }

    @Test
    void mapsExistingParentPathShapeFailureToStableErrorWithoutMutation() {
        DefaultExecutionContext parent = new DefaultExecutionContext(
                Map.of(),
                Map.of("order", 1),
                Map.of()
        );

        RuntimeFailure error = assertThrows(RuntimeFailure.class, () -> ContextMerger.merge(
                parent,
                List.of(new ContextPatch("first", 0, Map.of(
                        "output.ok", true,
                        "vars.order.id", 2
                ))),
                List.of(),
                ContextMergeStrategyRegistry.empty()
        ));

        assertEquals(ErrorCodes.RUNTIME_WRITE_CONFLICT, error.code());
        assertEquals("Cannot apply branch write path 'vars.order.id'", error.getMessage());
        assertFalse(parent.contains("output.ok"));
        assertEquals(1, parent.get("vars.order"));
    }

    @Test
    void rejectsDuplicateBranchIndexesForDistinctPathsRegardlessOfInputOrder() {
        ContextPatch first = patch("first", 0, "vars.a", 1);
        ContextPatch second = patch("second", 0, "output.b", 2);

        RuntimeFailure forward = assertThrows(RuntimeFailure.class, () -> ContextMerger.merge(
                context(), List.of(first, second), List.of(), ContextMergeStrategyRegistry.empty()
        ));
        RuntimeFailure reverse = assertThrows(RuntimeFailure.class, () -> ContextMerger.merge(
                context(), List.of(second, first), List.of(), ContextMergeStrategyRegistry.empty()
        ));

        assertEquals(ErrorCodes.RUNTIME_WRITE_CONFLICT, forward.code());
        assertEquals("Duplicate branch index: 0", forward.getMessage());
        assertEquals(forward.code(), reverse.code());
        assertEquals(forward.getMessage(), reverse.getMessage());
    }

    @ParameterizedTest
    @EnumSource(value = MergePolicy.class, names = {"FIRST", "LAST", "LIST", "CUSTOM"})
    void rejectsDuplicateBranchIndexesBeforeApplyingOrderSensitivePolicies(MergePolicy policy) {
        List<VariableDefinition> definitions = List.of(variable(
                "vars.value", policy, policy == MergePolicy.CUSTOM ? "custom" : null
        ));
        ContextMergeStrategyRegistry strategies = policy == MergePolicy.CUSTOM
                ? ContextMergeStrategyRegistry.of(Map.of(
                        "custom", (path, values) -> values.getFirst().value()))
                : ContextMergeStrategyRegistry.empty();

        RuntimeFailure error = assertThrows(RuntimeFailure.class, () -> ContextMerger.merge(
                context(),
                List.of(patch("second", 0, "vars.value", "B"), patch("first", 0, "vars.value", "A")),
                definitions,
                strategies
        ));

        assertEquals(ErrorCodes.RUNTIME_WRITE_CONFLICT, error.code());
        assertEquals("Duplicate branch index: 0", error.getMessage());
    }

    @ParameterizedTest
    @EnumSource(value = MergePolicy.class, names = {"MIN", "MAX"})
    void minAndMaxRejectNullValues(MergePolicy policy) {
        Map<String, Object> nullWrite = new LinkedHashMap<>();
        nullWrite.put("vars.value", null);

        RuntimeFailure error = assertThrows(RuntimeFailure.class, () -> ContextMerger.merge(
                context(),
                List.of(new ContextPatch("first", 0, nullWrite), patch("second", 1, "vars.value", "A")),
                List.of(variable("vars.value", policy, null)),
                ContextMergeStrategyRegistry.empty()
        ));

        assertEquals(ErrorCodes.RUNTIME_WRITE_CONFLICT, error.code());
        assertEquals("Merge values are not comparable for path 'vars.value'", error.getMessage());
    }

    @ParameterizedTest
    @EnumSource(value = MergePolicy.class, names = {"MIN", "MAX"})
    void minAndMaxRejectSameClassNonComparableValues(MergePolicy policy) {
        RuntimeFailure error = assertThrows(RuntimeFailure.class, () -> ContextMerger.merge(
                context(),
                List.of(
                        patch("first", 0, "vars.value", Map.of("value", "A")),
                        patch("second", 1, "vars.value", Map.of("value", "B"))
                ),
                List.of(variable("vars.value", policy, null)),
                ContextMergeStrategyRegistry.empty()
        ));

        assertEquals(ErrorCodes.RUNTIME_WRITE_CONFLICT, error.code());
        assertEquals("Merge values are not comparable for path 'vars.value'", error.getMessage());
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(doubles = {Double.NaN, Double.POSITIVE_INFINITY,
            Double.NEGATIVE_INFINITY})
    void rejectsNonFiniteSumInputsAtPatchBoundary(double value) {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> ContextMerger.merge(
                context(),
                List.of(patch("first", 0, "vars.total", 1), patch("second", 1, "vars.total", value)),
                List.of(variable("vars.total", MergePolicy.SUM, null)),
                ContextMergeStrategyRegistry.empty()
        ));

        assertEquals("Value must be plain JSON: null, string, boolean, finite number, string-keyed map, list, or array", error.getMessage());
    }

    @Test
    void sanitizesCustomStrategyExceptions() {
        RuntimeFailure error = assertThrows(RuntimeFailure.class, () -> ContextMerger.merge(
                context(),
                List.of(patch("first", 0, "vars.value", "A"), patch("second", 1, "vars.value", "B")),
                List.of(variable("vars.value", MergePolicy.CUSTOM, "broken")),
                ContextMergeStrategyRegistry.of(Map.of("broken", (path, values) -> {
                    throw new RuntimeFailure("YC-INTERNAL", "internal Java detail");
                }))
        ));

        assertEquals(ErrorCodes.RUNTIME_WRITE_CONFLICT, error.code());
        assertEquals("Custom merge strategy failed for path 'vars.value'", error.getMessage());
        assertFalse(error.getMessage().contains("internal Java detail"));
    }

    @Test
    void mapsInvalidPatchPathToStableRuntimeError() {
        Map<String, Object> writes = new LinkedHashMap<>();
        writes.put("vars..value", 1);

        RuntimeFailure error = assertThrows(RuntimeFailure.class, () -> ContextMerger.merge(
                context(),
                List.of(new ContextPatch("first", 0, writes)),
                List.of(),
                ContextMergeStrategyRegistry.empty()
        ));

        assertEquals(ErrorCodes.RUNTIME_WRITE_CONFLICT, error.code());
        assertEquals("Invalid branch write path 'vars..value'", error.getMessage());
    }

    @Test
    void mergingIntoBranchContextCapturesCommittedWritesInItsPatch() {
        DefaultExecutionContext parentBranch = DefaultExecutionContext.branch(
                context().snapshot(), "outer", 0
        );

        ContextMerger.merge(
                parentBranch,
                List.of(patch("inner", 0, "vars.value", 1)),
                List.of(),
                ContextMergeStrategyRegistry.empty()
        );

        assertEquals(Map.of("vars.value", 1), parentBranch.patch().writes());
    }

    private static ContextPatch patch(String branchNodeId, int branchIndex, String path, Object value) {
        Map<String, Object> writes = new LinkedHashMap<>();
        writes.put(path, value);
        return new ContextPatch(branchNodeId, branchIndex, writes);
    }

    private static VariableDefinition variable(String path, MergePolicy policy, String strategy) {
        return new VariableDefinition(path, null, com.yicore.runtime.ir.VariableDirection.LOCAL, false, null, policy, strategy, null);
    }

    private static DefaultExecutionContext context() {
        return new DefaultExecutionContext(Map.of(), Map.of(), Map.of());
    }
}
