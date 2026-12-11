/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.contract;

import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.ir.ExecutionLimits;
import com.yicore.runtime.ir.MergePolicy;
import com.yicore.runtime.ir.VariableDefinition;
import com.yicore.runtime.ir.VariableDirection;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InputContractValidatorTest {

    private final InputContractValidator validator = new InputContractValidator();

    @Test
    void requiredInputMissingFailsEvenWhenDefaultWasDeclared() {
        CompiledChain chain = chain(input(
                "input.orderId", "string", true, "must-not-mask-required"));

        EnginePlatformException failure = assertThrows(EnginePlatformException.class,
                () -> validator.validateAndNormalize(chain, Map.of()));

        assertEquals(EngineErrorCode.VALIDATION_FAILED, failure.code());
        assertTrue(failure.getMessage().contains("input.orderId"));
        assertTrue(failure.getMessage().contains("必填"));
    }

    @Test
    void optionalDefaultIsDeepCopiedForEveryExecution() {
        Map<String, Object> defaults = new LinkedHashMap<>();
        defaults.put("tags", new ArrayList<>(List.of("new")));
        CompiledChain chain = chain(input("input.profile", "json", false, defaults));

        Map<String, Object> first = validator.validateAndNormalize(chain, Map.of());
        Map<String, Object> second = validator.validateAndNormalize(chain, Map.of());

        assertEquals(defaults, first.get("profile"));
        assertEquals(first, second);
        assertNotSame(first.get("profile"), second.get("profile"));
    }

    @Test
    void inputTypesAreStrictAndNeverCoerced() {
        CompiledChain chain = chain(input("input.amount", "number", false, null));

        EnginePlatformException failure = assertThrows(EnginePlatformException.class,
                () -> validator.validateAndNormalize(chain, Map.of("amount", "3")));

        assertEquals(EngineErrorCode.VALIDATION_FAILED, failure.code());
        assertTrue(failure.getMessage().contains("number"));
    }

    @Test
    void ownsNestedCallerValuesWithoutMutatingTheRequest() {
        Map<String, Object> profile = new LinkedHashMap<>();
        profile.put("name", "Ada");
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("profile", profile);
        CompiledChain chain = chain(input("input.profile", "json", false, null));

        Map<String, Object> normalized = validator.validateAndNormalize(chain, request);
        profile.put("name", "Grace");

        assertEquals(Map.of("name", "Ada"), normalized.get("profile"));
        assertNotSame(profile, normalized.get("profile"));
    }

    @Test
    void nonInputDeclarationsDoNotCreateInputValues() {
        CompiledChain chain = chain(
                variable("output.summary", "string", VariableDirection.OUTPUT, "summary"),
                variable("vars.count", "number", VariableDirection.LOCAL, 3));

        Map<String, Object> normalized = validator.validateAndNormalize(chain, Map.of("raw", true));

        assertEquals(Map.of("raw", true), normalized);
        assertFalse(normalized.containsKey("summary"));
        assertFalse(normalized.containsKey("count"));
    }

    private static VariableDefinition input(
            String path, String type, boolean required, Object defaultValue) {
        return new VariableDefinition(path, type, VariableDirection.INPUT, required,
                defaultValue, MergePolicy.REJECT, null, path);
    }

    private static VariableDefinition variable(
            String path, String type, VariableDirection direction, Object defaultValue) {
        return new VariableDefinition(path, type, direction, false,
                defaultValue, MergePolicy.REJECT, null, path);
    }

    private static CompiledChain chain(VariableDefinition... variables) {
        return new CompiledChain(
                "orders", "Orders", "5", null, List.of(variables),
                ExecutionLimits.defaults(), "hash-5");
    }
}
