/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.semantics;

import com.yicore.runtime.budget.CancellationSource;
import com.yicore.runtime.compile.ChainDefinitionResolver;
import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.compile.DefaultRuntimeCompiler;
import com.yicore.runtime.component.ComponentContract;
import com.yicore.runtime.component.ComponentKind;
import com.yicore.runtime.component.ComponentRequest;
import com.yicore.runtime.component.ComponentResult;
import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.component.RuntimeComponent;
import com.yicore.runtime.execute.ExecutionOptions;
import com.yicore.runtime.execute.ExecutionResult;
import com.yicore.runtime.execute.TreeChainRuntime;
import com.yicore.runtime.ir.ChainDefinition;
import com.yicore.runtime.ir.ExecutionLimits;
import com.yicore.runtime.ir.IrDocument;
import com.yicore.runtime.ir.MergePolicy;
import com.yicore.runtime.ir.NodeDefinition;
import com.yicore.runtime.ir.NodeType;
import com.yicore.runtime.ir.ResiliencePolicy;
import com.yicore.runtime.ir.UiMetadata;
import com.yicore.runtime.ir.VariableDefinition;
import com.yicore.runtime.ir.VariableDirection;
import com.yicore.runtime.script.ScriptExecutorPort;
import com.yicore.runtime.trace.TraceSink;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;

final class RuntimeIrFixture {
    static final Instant NOW = Instant.parse("2026-07-29T04:00:00Z");

    private RuntimeIrFixture() {
    }

    static Harness harness(RuntimeComponent... components) {
        return harness((code, version) -> null, null, components);
    }

    static Harness harness(
            ChainDefinitionResolver resolver,
            ScriptExecutorPort scripts,
            RuntimeComponent... components
    ) {
        MutableComponentRegistry registry = new MutableComponentRegistry();
        for (RuntimeComponent component : components) {
            registry.register(component);
        }
        DefaultRuntimeCompiler compiler = new DefaultRuntimeCompiler(registry, resolver);
        TreeChainRuntime runtime = new TreeChainRuntime(
                compiler, registry, scripts, () -> "semantic-execution"
        );
        return new Harness(registry, compiler, runtime);
    }

    static RuntimeComponent action(String code, Execution execution) {
        return component(code, ComponentKind.ACTION, Set.of(), execution);
    }

    static RuntimeComponent action(String code, Set<String> writePaths, Execution execution) {
        return component(code, ComponentKind.ACTION, writePaths, execution);
    }

    static RuntimeComponent component(
            String code,
            ComponentKind kind,
            Set<String> writePaths,
            Execution execution
    ) {
        return new RuntimeComponent() {
            @Override
            public String code() {
                return code;
            }

            @Override
            public ComponentKind kind() {
                return kind;
            }

            @Override
            public ComponentContract contract() {
                return new ComponentContract(Set.of(), writePaths, Map.of());
            }

            @Override
            public ComponentResult execute(ComponentRequest request) throws Exception {
                return execution.execute(request);
            }
        };
    }

    static ExecutionOptions options() {
        return options(new CancellationSource(), Clock.fixed(NOW, ZoneOffset.UTC), null, null);
    }

    static ExecutionOptions options(
            CancellationSource cancellation,
            Clock clock,
            Executor executor,
            ExecutionLimits limitsOverride
    ) {
        return new ExecutionOptions(null, TraceSink.noop(), cancellation, clock, executor, limitsOverride);
    }

    static IrDocument document(String code, String version, NodeDefinition root) {
        return document(code, version, root, List.of(), ExecutionLimits.defaults());
    }

    static IrDocument document(
            String code,
            String version,
            NodeDefinition root,
            List<VariableDefinition> variables,
            ExecutionLimits limits
    ) {
        return new IrDocument(
                "1.1",
                new ChainDefinition(code, code, version, root, variables),
                limits,
                UiMetadata.empty()
        );
    }

    static VariableDefinition variable(String path, MergePolicy mergePolicy) {
        return new VariableDefinition(
                path, "json", VariableDirection.OUTPUT, false,
                null, mergePolicy, null, null
        );
    }

    static NodeDefinition componentNode(String id, String component) {
        return componentNode(id, component, null);
    }

    static NodeDefinition componentNode(String id, String component, ResiliencePolicy resilience) {
        return node(id, NodeType.COMPONENT, List.of(), null, null, null, null, Map.of(), null,
                null, null, List.of(), null, component, Map.of(), resilience, null, null, null,
                null, null, null, Map.of(), Map.of(), null, null, null, null, Map.of());
    }

    static NodeDefinition thenNode(String id, NodeDefinition... children) {
        return node(id, NodeType.THEN, List.of(children), null, null, null, null, Map.of(), null,
                null, null, List.of(), null, null, Map.of(), null, null, null, null,
                null, null, null, Map.of(), Map.of(), null, null, null, null, Map.of());
    }

    static NodeDefinition whenNode(
            String id,
            String mode,
            String failurePolicy,
            NodeDefinition... children
    ) {
        return node(id, NodeType.WHEN, List.of(children), null, null, null, null, Map.of(), null,
                null, null, List.of(), null, null, Map.of(), null, mode, failurePolicy, null,
                null, null, null, Map.of(), Map.of(), null, null, null, null, Map.of());
    }

    static NodeDefinition ifNode(
            String id,
            Object expression,
            NodeDefinition thenBranch,
            NodeDefinition elseBranch
    ) {
        return node(id, NodeType.IF, List.of(), null, null, thenBranch, elseBranch, Map.of(), null,
                null, null, List.of(), null, null, Map.of("conditionExpression", expression), null,
                null, null, null, null, null, null, Map.of(), Map.of(), null, null,
                null, null, Map.of());
    }

    static NodeDefinition switchNode(
            String id,
            String selectorPath,
            Map<String, NodeDefinition> cases,
            NodeDefinition defaultCase
    ) {
        return node(id, NodeType.SWITCH, List.of(), null, null, null, null, cases, defaultCase,
                null, null, List.of(), null, null,
                Map.of("selector", Map.of("kind", "PATH", "value", selectorPath)), null,
                null, null, null, null, null, null, Map.of(), Map.of(), null, null,
                null, null, Map.of());
    }

    static NodeDefinition forNode(String id, Object times, NodeDefinition body) {
        return node(id, NodeType.FOR, List.of(), body, null, null, null, Map.of(), null,
                null, null, List.of(), null, null, Map.of(), null, null, null, times,
                null, null, null, Map.of(), Map.of(), null, null, null, null, Map.of());
    }

    static NodeDefinition whileNode(String id, Object expression, NodeDefinition body) {
        return node(id, NodeType.WHILE, List.of(), body, null, null, null, Map.of(), null,
                null, null, List.of(), null, null, Map.of("conditionExpression", expression), null,
                null, null, null, null, null, null, Map.of(), Map.of(), null, null,
                null, null, Map.of());
    }

    static NodeDefinition iteratorNode(String id, String iterablePath, NodeDefinition body) {
        return node(id, NodeType.ITERATOR, List.of(), body, null, null, null, Map.of(), null,
                null, null, List.of(), null, null, Map.of(), null, null, null, null,
                iterablePath, null, null, Map.of(), Map.of(), null, null, null, null,
                Map.of());
    }

    static NodeDefinition preNode(String id, NodeDefinition pre, NodeDefinition body) {
        return node(id, NodeType.PRE, List.of(pre), body, null, null, null, Map.of(), null,
                null, null, List.of(), null, null, Map.of(), null, null, null, null,
                null, null, null, Map.of(), Map.of(), null, null, null, null, Map.of());
    }

    static NodeDefinition tryNode(
            String id,
            NodeDefinition body,
            NodeDefinition catchBody,
            List<String> catchMatch,
            String catchAs,
            NodeDefinition finallyBody
    ) {
        return node(id, NodeType.TRY, List.of(), body, null, null, null, Map.of(), null,
                catchBody, finallyBody, catchMatch, catchAs, null, Map.of(), null, null, null,
                null, null, null, null, Map.of(), Map.of(), null, null, null, null,
                Map.of());
    }

    static NodeDefinition breakNode(String id) {
        return node(id, NodeType.BREAK, List.of(), null, null, null, null, Map.of(), null,
                null, null, List.of(), null, null, Map.of(), null, null, null, null,
                null, null, null, Map.of(), Map.of(), null, null, null, null, Map.of());
    }

    static NodeDefinition haltNode(String id, String status) {
        return node(id, NodeType.HALT, List.of(), null, null, null, null, Map.of(), null,
                null, null, List.of(), null, null, Map.of(), null, null, null, null,
                null, null, null, Map.of(), Map.of(), status, "stop", null, null,
                Map.of());
    }



    static Map<String, Object> rule(String leftPath, String operator, Object rightLiteral) {
        return Map.of(
                "logic", "RULE",
                "rule", Map.of(
                        "leftPath", leftPath,
                        "operator", operator,
                        "rightLiteral", rightLiteral
                )
        );
    }

    private static NodeDefinition node(
            String id,
            NodeType type,
            List<NodeDefinition> children,
            NodeDefinition body,
            NodeDefinition condition,
            NodeDefinition thenBranch,
            NodeDefinition elseBranch,
            Map<String, NodeDefinition> cases,
            NodeDefinition defaultCase,
            NodeDefinition catchBody,
            NodeDefinition finallyBody,
            List<String> catchMatch,
            String catchAs,
            String component,
            Map<String, Object> config,
            ResiliencePolicy resilience,
            String whenMode,
            String failurePolicy,
            Object times,
            String iterablePath,
            String itemVar,
            String indexVar,
            Map<String, String> inputMap,
            Map<String, String> outputMap,
            String haltStatus,
            String haltMessage,
            String language,
            com.yicore.runtime.ir.ScriptReference scriptRef,
            Map<String, Object> extensions
    ) {
        return new NodeDefinition(
                id, type, null, children, body, condition, thenBranch, elseBranch, cases,
                defaultCase, catchBody, finallyBody, catchMatch, catchAs, component, config,
                resilience, whenMode, failurePolicy, times, iterablePath, itemVar, indexVar, inputMap, outputMap, haltStatus, haltMessage, language,
                scriptRef, extensions, null
        );
    }

    record Harness(
            MutableComponentRegistry components,
            DefaultRuntimeCompiler compiler,
            TreeChainRuntime runtime
    ) {
        CompiledChain compile(NodeDefinition root) {
            return compile("semantic-chain", "1", root, List.of(), ExecutionLimits.defaults());
        }

        CompiledChain compile(
                String code,
                String version,
                NodeDefinition root,
                List<VariableDefinition> variables,
                ExecutionLimits limits
        ) {
            return compiler.compile(document(code, version, root, variables, limits));
        }

        ExecutionResult execute(CompiledChain chain, Map<String, Object> input) {
            return runtime.execute(chain, input, options());
        }
    }

    @FunctionalInterface
    interface Execution {
        ComponentResult execute(ComponentRequest request) throws Exception;
    }
}
