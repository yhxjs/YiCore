/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.config;

import com.yicore.runtime.compile.ChainDefinitionResolver;
import com.yicore.runtime.compile.CompileException;
import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.compile.RuntimeCompiler;
import com.yicore.runtime.component.ComponentContract;
import com.yicore.runtime.component.ComponentKind;
import com.yicore.runtime.component.ComponentRequest;
import com.yicore.runtime.component.ComponentResult;
import com.yicore.runtime.component.RuntimeComponent;
import com.yicore.runtime.component.VoidResult;
import com.yicore.runtime.context.BranchValue;
import com.yicore.runtime.context.ContextMergeStrategy;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.execute.ExecutionOptions;
import com.yicore.runtime.execute.ExecutionResult;
import com.yicore.runtime.execute.ExecutionStatus;
import com.yicore.runtime.execute.TreeChainRuntime;
import com.yicore.runtime.ir.ChainDefinition;
import com.yicore.runtime.ir.ExecutionLimits;
import com.yicore.runtime.ir.IrDocument;
import com.yicore.runtime.ir.MergePolicy;
import com.yicore.runtime.ir.NodeDefinition;
import com.yicore.runtime.ir.NodeType;
import com.yicore.runtime.ir.UiMetadata;
import com.yicore.runtime.ir.VariableDefinition;
import com.yicore.runtime.ir.VariableDirection;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CustomMergeStrategyRuntimeWiringTest {

    private static final ComponentContract EMPTY_CONTRACT =
            new ComponentContract(Set.of(), Set.of(), Map.of());

    @Test
    void compilerAndRuntimeUseSpringRegistryToMergeParallelWritesInBranchOrder() throws Exception {
        AtomicReference<String> mergedPath = new AtomicReference<>();
        AtomicReference<List<BranchValue>> mergedValues = new AtomicReference<>();
        ContextMergeStrategy orderedJoin = (path, values) -> {
            mergedPath.set(path);
            mergedValues.set(List.copyOf(values));
            return values.stream()
                    .map(BranchValue::value)
                    .map(Object::toString)
                    .collect(Collectors.joining("|"));
        };

        try (AnnotationConfigApplicationContext context = startContext(orderedJoin)) {
            RuntimeCompiler compiler = context.getBean(RuntimeCompiler.class);
            TreeChainRuntime runtime = context.getBean(TreeChainRuntime.class);
            CompiledChain chain = compiler.compile(document("orderedJoin"));
            ExecutionResult result = runtime.execute(chain, Map.of(), ExecutionOptions.defaults());

            assertEquals(ExecutionStatus.SUCCEEDED, result.status());
            assertEquals("left|right", result.output().get("value"));
            assertEquals("output.value", mergedPath.get());
            assertEquals(List.of(0, 1), mergedValues.get().stream().map(BranchValue::branchIndex).toList());
            assertEquals(List.of("left-node", "right-node"),
                    mergedValues.get().stream().map(BranchValue::branchNodeId).toList());
            assertEquals(List.of("left", "right"),
                    mergedValues.get().stream().map(BranchValue::value).toList());
        }
    }

    @Test
    void compilerRejectsUnregisteredCustomMergeStrategy() {
        ContextMergeStrategy orderedJoin = (path, values) -> values;

        try (AnnotationConfigApplicationContext context = startContext(orderedJoin)) {
            RuntimeCompiler compiler = context.getBean(RuntimeCompiler.class);

            CompileException error = assertThrows(
                    CompileException.class,
                    () -> compiler.compile(document("missingStrategy"))
            );

            assertEquals(ErrorCodes.COMPILE_SCHEMA, error.code());
        }
    }

    private static AnnotationConfigApplicationContext startContext(ContextMergeStrategy orderedJoin) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        List<RuntimeComponent> components = List.of(
                new NoopComponent("varAssign", ComponentKind.ACTION),
                new NoopComponent("conditionJudge", ComponentKind.CONDITION),
                new NoopComponent("actionTrigger", ComponentKind.ACTION),
                new OutputComponent("left", "left"),
                new OutputComponent("right", "right")
        );
        for (int index = 0; index < components.size(); index++) {
            RuntimeComponent component = components.get(index);
            context.registerBean("runtimeComponent" + index, RuntimeComponent.class, () -> component);
        }
        context.registerBean("orderedJoin", ContextMergeStrategy.class, () -> orderedJoin);
        context.registerBean(ChainDefinitionResolver.class, () -> (code, version) -> null);
        context.register(RuntimeComponentConfiguration.class);
        context.refresh();
        return context;
    }

    private static IrDocument document(String customStrategy) {
        return new IrDocument(
                "1.1",
                new ChainDefinition("custom-merge", "Custom merge", "1", whenNode(), List.of(
                        new VariableDefinition(
                                "output.value",
                                "string",
                                VariableDirection.OUTPUT,
                                false,
                                null,
                                MergePolicy.CUSTOM,
                                customStrategy,
                                null
                        )
                )),
                ExecutionLimits.defaults(),
                UiMetadata.empty()
        );
    }

    private static NodeDefinition whenNode() {
        return new NodeDefinition(
                "parallel", NodeType.WHEN, null,
                List.of(componentNode("left-node", "left"), componentNode("right-node", "right")),
                null, null, null, null, Map.of(), null,
                null, null, List.of(), null, null, Map.of(), null, "ALL", "WAIT_ALL", null,
                null, null, null, Map.of(), Map.of(), null, null, null, null, Map.of(), null
        );
    }

    private static NodeDefinition componentNode(String id, String component) {
        return new NodeDefinition(
                id, NodeType.COMPONENT, null, List.of(), null, null, null, null, Map.of(), null,
                null, null, List.of(), null, component, Map.of(), null, null, null, null,
                null, null, null, Map.of(), Map.of(), null, null, null, null, Map.of(), null
        );
    }

    private record NoopComponent(String code, ComponentKind kind) implements RuntimeComponent {
        @Override
        public ComponentContract contract() {
            return EMPTY_CONTRACT;
        }

        @Override
        public ComponentResult execute(ComponentRequest request) {
            return VoidResult.INSTANCE;
        }
    }

    private record OutputComponent(String code, String value) implements RuntimeComponent {
        @Override
        public ComponentKind kind() {
            return ComponentKind.ACTION;
        }

        @Override
        public ComponentContract contract() {
            return new ComponentContract(Set.of(), Set.of("output.value"), Map.of());
        }

        @Override
        public ComponentResult execute(ComponentRequest request) {
            request.vars().set("output.value", value);
            return VoidResult.INSTANCE;
        }
    }
}
