/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.authoring;

import com.yicore.runtime.compile.CompileException;
import com.yicore.runtime.compile.DefaultRuntimeCompiler;
import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.context.ContextMergeStrategyRegistry;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.ir.ChainDefinition;
import com.yicore.runtime.ir.ExecutionLimits;
import com.yicore.runtime.ir.IrCodec;
import com.yicore.runtime.ir.IrDocument;
import com.yicore.runtime.ir.MergePolicy;
import com.yicore.runtime.ir.UiMetadata;
import com.yicore.runtime.ir.VariableDefinition;
import com.yicore.runtime.ir.VariableDirection;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ContextMergeStrategyAuthoringContractTest {

    private static final ContextMergeStrategyRegistry STRATEGIES = ContextMergeStrategyRegistry.of(Map.of(
            "priorityMerge", (path, values) -> values.getFirst().value(),
            "orderedJoin", (path, values) -> values.getLast().value()
    ));

    @Test
    void authoringOptionsComeDirectlyFromRegistryNames() {
        List<ContextMergeStrategyOption> options = authoringOptions(STRATEGIES);

        assertEquals(STRATEGIES.names(), options.stream()
                .map(ContextMergeStrategyOption::name)
                .collect(Collectors.toSet()));
        assertEquals(List.of("orderedJoin", "priorityMerge"), options.stream()
                .map(ContextMergeStrategyOption::name)
                .toList());
    }

    @Test
    void registeredCustomStrategyCompiles() {
        assertDoesNotThrow(() -> compiler().compile(document(MergePolicy.CUSTOM, "orderedJoin")));
    }

    @Test
    void unknownAndBlankCustomStrategiesFailCompilation() {
        assertSchema(document(MergePolicy.CUSTOM, "missing"));
        assertSchema(document(MergePolicy.CUSTOM, " "));
        assertSchema(document(MergePolicy.CUSTOM, null));
    }

    @Test
    void nonCustomPoliciesRejectAnyProvidedStrategy() {
        Set.of(MergePolicy.REJECT, MergePolicy.FIRST, MergePolicy.LAST, MergePolicy.LIST,
                        MergePolicy.SUM, MergePolicy.MIN, MergePolicy.MAX)
                .forEach(policy -> assertSchema(document(policy, "orderedJoin")));
    }

    private static List<ContextMergeStrategyOption> authoringOptions(
            ContextMergeStrategyRegistry registry
    ) {
        return registry.names().stream()
                .map(ContextMergeStrategyOption::new)
                .toList();
    }

    private static DefaultRuntimeCompiler compiler() {
        return new DefaultRuntimeCompiler(new MutableComponentRegistry(), (code, version) -> null, STRATEGIES);
    }

    private static void assertSchema(IrDocument document) {
        CompileException error = assertThrows(CompileException.class, () -> compiler().compile(document));
        assertEquals(ErrorCodes.COMPILE_SCHEMA, error.code());
    }

    private static IrDocument document(MergePolicy policy, String customStrategy) {
        IrDocument base = new IrCodec().decode("""
                {
                  "schemaVersion":"1.1",
                  "chain":{
                    "code":"authoring-contract",
                    "name":"Authoring contract",
                    "version":"1",
                    "root":{"id":"halt-1","type":"HALT","extensions":{}},
                    "variables":[]
                  },
                  "limits":{
                    "timeoutMs":30000,
                    "maxIterations":1000,
                    "maxParallelism":16,
                    "maxDepth":32,
                    "maxNodeExecutions":10000,
                    "maxContextBytes":10485760
                  },
                  "ui":{
                    "positions":{"halt-1":{"x":0,"y":0}},
                    "viewport":{"x":0,"y":0,"zoom":1},
                    "notes":{},
                    "collapsedNodeIds":[]
                  }
                }
                """);
        VariableDefinition variable = new VariableDefinition(
                "vars.value",
                "json",
                VariableDirection.LOCAL,
                false,
                Map.of(),
                policy,
                customStrategy,
                null
        );
        ChainDefinition chain = new ChainDefinition(
                base.chain().code(),
                base.chain().name(),
                base.chain().version(),
                base.chain().root(),
                List.of(variable)
        );
        return new IrDocument("1.1", chain, ExecutionLimits.defaults(), UiMetadata.empty());
    }

    private record ContextMergeStrategyOption(String name) {
    }
}
