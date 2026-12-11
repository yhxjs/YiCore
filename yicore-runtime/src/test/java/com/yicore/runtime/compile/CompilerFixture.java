/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.compile;

import com.yicore.runtime.component.ComponentContract;
import com.yicore.runtime.component.ComponentKind;
import com.yicore.runtime.component.ComponentRequest;
import com.yicore.runtime.component.ComponentResult;
import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.component.RuntimeComponent;
import com.yicore.runtime.component.VoidResult;
import com.yicore.runtime.ir.ChainDefinition;
import com.yicore.runtime.ir.ExecutionLimits;
import com.yicore.runtime.ir.IrDocument;
import com.yicore.runtime.ir.MergePolicy;
import com.yicore.runtime.ir.NodeDefinition;
import com.yicore.runtime.ir.NodeType;
import com.yicore.runtime.ir.ResiliencePolicy;
import com.yicore.runtime.ir.ScriptReference;
import com.yicore.runtime.ir.UiMetadata;
import com.yicore.runtime.ir.VariableDefinition;

import java.util.List;
import java.util.Map;
import java.util.Set;

final class CompilerFixture {
    private CompilerFixture() {
    }

    static MutableComponentRegistry registry(RuntimeComponent... components) {
        MutableComponentRegistry registry = new MutableComponentRegistry();
        for (RuntimeComponent component : components) {
            registry.register(component);
        }
        return registry;
    }

    static RuntimeComponent component(String code, ComponentKind kind, Set<String> reads, Set<String> writes) {
        ComponentContract contract = new ComponentContract(reads, writes, Map.of("type", "object"));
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
                return contract;
            }

            @Override
            public ComponentResult execute(ComponentRequest request) {
                return VoidResult.INSTANCE;
            }
        };
    }

    static IrDocument document(String code, String version, NodeDefinition root) {
        return document(code, "Display " + code, version, root, List.of(), ExecutionLimits.defaults(),
                UiMetadata.empty());
    }

    static IrDocument document(
            String code,
            String name,
            String version,
            NodeDefinition root,
            List<VariableDefinition> variables,
            ExecutionLimits limits,
            UiMetadata ui
    ) {
        return new IrDocument("1.1", new ChainDefinition(code, name, version, root, variables), limits, ui);
    }

    static NodeDefinition node(String id, NodeType type) {
        return node(id, type, List.of(), null, null, null, null, Map.of(), null, null, null,
                List.of(), null, null, Map.of(), null, null, null, null, null, null, null, Map.of(), Map.of(), null, null, null, null, Map.of());
    }

    static NodeDefinition componentNode(String id, String component, Map<String, Object> config) {
        return node(id, NodeType.COMPONENT, List.of(), null, null, null, null, Map.of(), null, null, null,
                List.of(), null, component, config, null, null, null, null, null, null, null, Map.of(), Map.of(), null, null, null, null, Map.of());
    }

    static NodeDefinition componentNode(
            String id,
            String component,
            Map<String, Object> config,
            ResiliencePolicy resilience
    ) {
        return node(id, NodeType.COMPONENT, List.of(), null, null, null, null, Map.of(), null, null, null,
                List.of(), null, component, config, resilience, null, null, null, null, null, null, Map.of(), Map.of(), null, null, null, null, Map.of());
    }

    static NodeDefinition thenNode(String id, NodeDefinition... children) {
        return node(id, NodeType.THEN, List.of(children), null, null, null, null, Map.of(), null, null, null,
                List.of(), null, null, Map.of(), null, null, null, null, null, null, null, Map.of(), Map.of(), null, null, null, null, Map.of());
    }

    static NodeDefinition whenNode(String id, NodeDefinition... children) {
        return node(id, NodeType.WHEN, List.of(children), null, null, null, null, Map.of(), null, null, null,
                List.of(), null, null, Map.of(), null, "ALL", "FAIL_FAST", null, null, null, null, Map.of(), Map.of(), null, null, null, null, Map.of());
    }

    static NodeDefinition ifNode(String id, NodeDefinition condition, NodeDefinition thenBranch) {
        return node(id, NodeType.IF, List.of(), null, condition, thenBranch, null, Map.of(), null, null, null,
                List.of(), null, null, Map.of(), null, null, null, null, null, null, null, Map.of(), Map.of(), null, null, null, null, Map.of());
    }

    static NodeDefinition whileNode(String id, NodeDefinition condition, NodeDefinition body) {
        return node(id, NodeType.WHILE, List.of(), body, condition, null, null, Map.of(), null, null, null,
                List.of(), null, null, Map.of(), null, null, null, null, null, null, null, Map.of(), Map.of(), null, null, null, null, Map.of());
    }

    static NodeDefinition forNode(String id, Object times, NodeDefinition body) {
        return node(id, NodeType.FOR, List.of(), body, null, null, null, Map.of(), null, null, null,
                List.of(), null, null, Map.of(), null, null, null, times, null, null, null, Map.of(), Map.of(), null, null, null, null, Map.of());
    }

    static NodeDefinition tryNode(
            String id,
            NodeDefinition body,
            NodeDefinition catchBody,
            List<String> catchMatch,
            String catchAs,
            NodeDefinition finallyBody
    ) {
        return node(id, NodeType.TRY, List.of(), body, null, null, null, Map.of(), null, catchBody, finallyBody,
                catchMatch, catchAs, null, Map.of(), null, null, null, null, null, null, null, Map.of(), Map.of(), null, null, null, null, Map.of());
    }

    static NodeDefinition withHandlers(
            NodeDefinition source,
            NodeDefinition catchBody,
            List<String> catchMatch,
            String catchAs,
            NodeDefinition finallyBody
    ) {
        return node(source.id(), source.type(), source.children(), source.body(), source.condition(),
                source.thenBranch(), source.elseBranch(), source.cases(), source.defaultCase(), catchBody,
                finallyBody, catchMatch, catchAs, source.component(), source.config(), source.resilience(),
                source.whenMode(), source.failurePolicy(), source.times(), source.iterablePath(), source.itemVar(),
                source.indexVar(), source.inputMap(), source.outputMap(),
                source.haltStatus(), source.haltMessage(), source.language(), source.scriptRef(), source.extensions());
    }

    static NodeDefinition componentRef(String id, String code, String version) {
        return new com.fasterxml.jackson.databind.ObjectMapper().convertValue(Map.of(
                "id", id, "type", "COMPONENT_REF", "componentRef", Map.of("code", code, "version", version)), NodeDefinition.class);
    }

    static NodeDefinition script(String id, String code, String version) {
        return scriptNodeWithLibrary(id, code, version, "none");
    }

    static NodeDefinition scriptNodeWithLibrary(
            String id,
            String code,
            String version,
            String libraryVersion
    ) {
        return node(id, NodeType.SCRIPT, List.of(), null, null, null, null, Map.of(), null, null, null,
                List.of(), null, null, Map.of(), null, null, null, null, null, null, null, Map.of(), Map.of(), null, null, "groovy",
                new ScriptReference(code, version, libraryVersion), Map.of());
    }

    static NodeDefinition switchNode(
            String id,
            NodeDefinition selector,
            Map<String, NodeDefinition> cases,
            NodeDefinition defaultCase
    ) {
        return node(id, NodeType.SWITCH, List.of(), null, selector, null, null, cases, defaultCase, null, null,
                List.of(), null, null, Map.of(), null, null, null, null, null, null, null, Map.of(), Map.of(), null, null, null, null, Map.of());
    }

    static VariableDefinition variable(String path, MergePolicy policy) {
        return new VariableDefinition(path, "json", com.yicore.runtime.ir.VariableDirection.LOCAL, false, null, policy, null, null);
    }

    static NodeDefinition node(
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
            ScriptReference scriptRef,
            Map<String, Object> extensions
    ) {
        return new NodeDefinition(id, type, null, children, body, condition, thenBranch, elseBranch, cases,
                defaultCase, catchBody, finallyBody, catchMatch, catchAs, component, config, resilience, whenMode,
                failurePolicy, times, iterablePath, itemVar, indexVar, inputMap, outputMap,
                haltStatus, haltMessage, language, scriptRef, extensions, null);
    }
}
