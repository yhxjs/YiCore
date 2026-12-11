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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OutputContractProjectorTest {

    @Test
    void returnsOnlyDeclaredOutputsAndCopiesDefaultsPerExecution() {
        Map<String, Object> defaultSummary = new LinkedHashMap<>();
        defaultSummary.put("state", "NEW");
        CompiledChain chain = chain(new VariableDefinition(
                "output.summary", "json", VariableDirection.OUTPUT, false,
                defaultSummary, MergePolicy.REJECT, null, "summary"));

        OutputContractProjector projector = new OutputContractProjector();
        Map<String, Object> first = projector.project(chain, Map.of("internal", "hidden"));
        Map<String, Object> second = projector.project(chain, Map.of("internal", "hidden"));

        assertEquals(Map.of("summary", Map.of("state", "NEW")), first);
        assertEquals(first, second);
        assertNotSame(first.get("summary"), second.get("summary"));
    }

    @Test
    void rejectsDeclaredOutputTypeMismatchWithStablePlatformError() {
        CompiledChain chain = chain(new VariableDefinition(
                "output.total", "number", VariableDirection.OUTPUT, false,
                null, MergePolicy.REJECT, null, "total"));

        EnginePlatformException failure = assertThrows(EnginePlatformException.class,
                () -> new OutputContractProjector().project(chain, Map.of("total", "3")));

        assertEquals(EngineErrorCode.VALIDATION_FAILED, failure.code());
        assertTrue(failure.getMessage().contains("output.total"));
    }

    private static CompiledChain chain(VariableDefinition... variables) {
        return new CompiledChain(
                "orders", "Orders", "5", null, List.of(variables),
                ExecutionLimits.defaults(), "hash-5");
    }
}
