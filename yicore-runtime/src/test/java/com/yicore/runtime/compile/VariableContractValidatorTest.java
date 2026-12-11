/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.compile;

import com.yicore.runtime.context.ContextMergeStrategyRegistry;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.ir.MergePolicy;
import com.yicore.runtime.ir.ExecutionLimits;
import com.yicore.runtime.ir.VariableDefinition;
import com.yicore.runtime.ir.VariableDirection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class VariableContractValidatorTest {

    private static final ContextMergeStrategyRegistry STRATEGIES = ContextMergeStrategyRegistry.of(Map.of(
            "merge", (path, values) -> values.getLast().value()
    ));

    @ParameterizedTest(name = "{0} {2} required={3} {5}")
    @MethodSource("validVariableMatrix")
    void acceptsEveryDirectionTypeRequiredDefaultAndMergeCombination(
            VariableDirection direction,
            String path,
            String type,
            boolean required,
            Object defaultValue,
            MergePolicy policy,
            String strategy
    ) {
        assertDoesNotThrow(() -> VariableContractValidator.validate(
                List.of(variable(path, type, direction, required, defaultValue, policy, strategy)), STRATEGIES));
    }

    @ParameterizedTest(name = "{0} rejects {2}")
    @MethodSource("invalidDirectionNamespaces")
    void rejectsEveryWrongDirectionNamespace(
            VariableDirection direction,
            String invalidPath
    ) {
        assertSchema(List.of(variable(invalidPath, "string", direction, false, "value", MergePolicy.REJECT, null)));
    }

    @ParameterizedTest(name = "{0} {2}")
    @MethodSource("invalidDefaultValueMatrix")
    void rejectsEveryWrongDefaultTypeForEveryDirection(
            VariableDirection direction,
            String path,
            String type,
            Object invalid
    ) {
        assertSchema(List.of(variable(path, type, direction, false, invalid, MergePolicy.REJECT, null)));
    }

    @ParameterizedTest
    @MethodSource("nonInputDirections")
    void requiredIsRejectedOutsideInput(VariableDirection direction, String path) {
        assertSchema(List.of(variable(path, "string", direction, true, "value", MergePolicy.REJECT, null)));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void acceptsInputWithNullDefaultForEitherRequiredSetting(boolean required) {
        assertDoesNotThrow(() -> VariableContractValidator.validate(List.of(
                variable("input.value", "string", VariableDirection.INPUT, required, null, MergePolicy.REJECT, null)),
                STRATEGIES));
    }

    @ParameterizedTest
    @MethodSource("nonCustomPolicies")
    void nonCustomPoliciesRejectEveryProvidedStrategy(MergePolicy policy) {
        assertDoesNotThrow(() -> VariableContractValidator.validate(List.of(
                variable("input.value", "string", VariableDirection.INPUT, false, "value", policy, null)),
                STRATEGIES));
        assertSchema(List.of(variable("input.value", "string", VariableDirection.INPUT, false,
                "value", policy, " ")));
        assertSchema(List.of(variable("input.value", "string", VariableDirection.INPUT, false,
                "value", policy, "merge")));
    }

    @ParameterizedTest
    @MethodSource("customStrategies")
    void customRequiresARegisteredNonBlankStrategy(String strategyName, boolean valid) {
        List<VariableDefinition> variables = List.of(variable("vars.value", "json", VariableDirection.LOCAL,
                false, Map.of(), MergePolicy.CUSTOM, strategyName));
        if (valid) {
            assertDoesNotThrow(() -> VariableContractValidator.validate(variables, STRATEGIES));
        } else {
            assertSchema(variables);
        }
    }

    @Test
    void rejectsDuplicatePaths() {
        VariableDefinition variable = variable("vars.value", "string", VariableDirection.LOCAL, false,
                null, MergePolicy.REJECT, null);
        assertSchema(List.of(variable, variable));
    }

    @Test
    void rejectsDefaultPathsThatExceedMaterializationOrDepthLimits() {
        int firstDisallowedIndex = ExecutionLimits.hardMax().maxIterations();

        assertSchema(List.of(variable("vars.items." + firstDisallowedIndex + ".name", "string",
                VariableDirection.LOCAL, false, "value", MergePolicy.REJECT, null)));
        assertSchema(List.of(variable(deepPath(ExecutionLimits.hardMax().maxDepth() + 1), "string",
                VariableDirection.LOCAL, false, "value", MergePolicy.REJECT, null)));
    }

    @Test
    void acceptsUnmaterializedPathsBeyondDefaultLimits() {
        int firstDisallowedIndex = ExecutionLimits.hardMax().maxIterations();

        assertDoesNotThrow(() -> VariableContractValidator.validate(List.of(
                variable("vars.items." + firstDisallowedIndex + ".name", "string",
                        VariableDirection.LOCAL, false, null, MergePolicy.REJECT, null),
                variable(deepPath(ExecutionLimits.hardMax().maxDepth() + 1), "string",
                        VariableDirection.LOCAL, false, null, MergePolicy.REJECT, null)
        ), STRATEGIES));
    }

    @Test
    void acceptsMaterializableBoundaryPathsAndNumericNamespaceKey() {
        int lastAllowedIndex = ExecutionLimits.hardMax().maxIterations() - 1;

        assertDoesNotThrow(() -> VariableContractValidator.validate(List.of(
                variable("vars.items." + lastAllowedIndex + ".name", "string",
                        VariableDirection.LOCAL, false, "value", MergePolicy.REJECT, null),
                variable(deepPath(ExecutionLimits.hardMax().maxDepth()), "string",
                        VariableDirection.LOCAL, false, "value", MergePolicy.REJECT, null),
                variable("vars.2147483647", "string", VariableDirection.LOCAL,
                        false, "value", MergePolicy.REJECT, null)
        ), STRATEGIES));
    }

    static Stream<Arguments> validVariableMatrix() {
        return Stream.of(VariableDirection.values()).flatMap(direction -> TYPE_DEFAULTS.stream().flatMap(values ->
                Stream.of(MergePolicy.values()).flatMap(policy -> requiredValues(direction).map(required -> Arguments.of(
                        direction,
                        pathFor(direction),
                        values.type(),
                        required,
                        values.valid(),
                        policy,
                        policy == MergePolicy.CUSTOM ? "merge" : null
                )))
        ));
    }

    static Stream<Arguments> invalidDirectionNamespaces() {
        return Stream.of(
                Arguments.of(VariableDirection.INPUT, "output.value"),
                Arguments.of(VariableDirection.INPUT, "vars.value"),
                Arguments.of(VariableDirection.OUTPUT, "input.value"),
                Arguments.of(VariableDirection.OUTPUT, "vars.value"),
                Arguments.of(VariableDirection.LOCAL, "input.value"),
                Arguments.of(VariableDirection.LOCAL, "output.value")
        );
    }

    static Stream<Arguments> invalidDefaultValueMatrix() {
        return Stream.of(VariableDirection.values()).flatMap(direction -> TYPE_DEFAULTS.stream().map(values ->
                Arguments.of(direction, pathFor(direction), values.type(), values.invalid())
        ));
    }

    static Stream<Arguments> nonInputDirections() {
        return Stream.of(
                Arguments.of(VariableDirection.OUTPUT, "output.value"),
                Arguments.of(VariableDirection.LOCAL, "vars.value")
        );
    }

    static Stream<MergePolicy> nonCustomPolicies() {
        return Stream.of(MergePolicy.values()).filter(policy -> policy != MergePolicy.CUSTOM);
    }

    static Stream<Arguments> customStrategies() {
        return Stream.of(
                Arguments.of(null, false),
                Arguments.of(" ", false),
                Arguments.of("missing", false),
                Arguments.of("merge", true)
        );
    }

    private static Stream<Boolean> requiredValues(VariableDirection direction) {
        return direction == VariableDirection.INPUT ? Stream.of(false, true) : Stream.of(false);
    }

    private static String pathFor(VariableDirection direction) {
        return switch (direction) {
            case INPUT -> "input.value";
            case OUTPUT -> "output.value";
            case LOCAL -> "vars.value";
        };
    }

    private static void assertSchema(List<VariableDefinition> variables) {
        CompileException error = assertThrows(
                CompileException.class,
                () -> VariableContractValidator.validate(variables, STRATEGIES)
        );
        assertEquals(ErrorCodes.COMPILE_SCHEMA, error.code());
    }

    private static VariableDefinition variable(
            String path,
            String type,
            VariableDirection direction,
            boolean required,
            Object defaultValue,
            MergePolicy mergePolicy,
            String customStrategy
    ) {
        return new VariableDefinition(
                path, type, direction, required, defaultValue, mergePolicy, customStrategy, "description");
    }

    private static String deepPath(int depth) {
        StringBuilder path = new StringBuilder("vars");
        for (int index = 1; index < depth; index++) {
            path.append(".segment");
        }
        return path.toString();
    }

    private static final List<TypeDefaults> TYPE_DEFAULTS = List.of(
            new TypeDefaults("string", "value", 1),
            new TypeDefaults("number", new BigDecimal("1.5"), "1.5"),
            new TypeDefaults("boolean", true, "true"),
            new TypeDefaults("json", Map.of("nested", List.of(1)), new Object()),
            new TypeDefaults("list", List.of(Map.of("id", 1)), Map.of("id", 1))
    );

    private record TypeDefaults(String type, Object valid, Object invalid) {
    }
}
