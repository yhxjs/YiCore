/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.compile;

import com.yicore.runtime.component.ComponentContract;
import com.yicore.runtime.component.ComponentKind;
import com.yicore.runtime.component.RuntimeComponent;
import com.yicore.runtime.condition.ConditionExpression;
import com.yicore.runtime.condition.ConditionLogic;
import com.yicore.runtime.condition.SelectorKind;
import com.yicore.runtime.condition.SwitchSelector;
import com.yicore.runtime.ir.NodeDefinition;
import com.yicore.runtime.ir.NodeType;
import com.yicore.runtime.ir.ResiliencePolicy;
import com.yicore.runtime.ir.ScriptReference;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

final class CompiledNodeFactory {

    CompiledNode createComponentReference(NodeDefinition source, CompiledChain child, ComponentInvocation contract) {
        CompiledNode node = createLeaf(source, null, child);
        return new CompiledNode(node.sourceNodeId(), node.type(), node.children(), node.body(), node.condition(),
                node.thenBranch(), node.elseBranch(), node.cases(), node.defaultCase(), node.catchBody(), node.finallyBody(),
                node.catchMatch(), node.catchAs(), node.componentCode(), node.componentKind(), node.component(), node.config(),
                node.resilience(), node.whenMode(), node.failurePolicy(), node.times(), node.iterablePath(), node.itemVar(),
                node.indexVar(), child.code(), child.version(), child, node.inputMap(), node.outputMap(), node.haltStatus(),
                node.haltMessage(), node.language(), node.scriptRef(), node.extensions(), node.readPaths(), node.writePaths(),
                node.conditionExpression(), node.switchSelector(), node.breakTargetId(), contract);
    }

    CompiledNode createLeaf(
            NodeDefinition source,
            ComponentBinding componentBinding,
            CompiledChain child
    ) {
        return createNode(
                source.id(), source.type(), List.of(), null, null, null, null, Map.of(), null,
                null, null, List.of(), null,
                componentBinding == null ? null : componentBinding.code(),
                componentBinding,
                source.config(), source.resilience(),
                source.whenMode(), source.failurePolicy(), source.times(), source.iterablePath(),
                source.itemVar(), source.indexVar(), null, null, child,
                source.inputMap(), source.outputMap(), source.haltStatus(), source.haltMessage(),
                source.language(), source.scriptRef(), source.extensions()
        );
    }

    CompiledNode createContainer(
            NodeDefinition source,
            NodeType type,
            List<CompiledNode> children,
            CompiledNode body,
            CompiledNode condition,
            CompiledNode thenBranch,
            CompiledNode elseBranch,
            Map<String, CompiledNode> cases,
            CompiledNode defaultCase,
            String whenMode,
            String failurePolicy
    ) {
        return createNode(
                source.id(), type, children, body, condition, thenBranch, elseBranch, cases, defaultCase,
                null, null, List.of(), null, null, null, source.config(), source.resilience(), whenMode,
                failurePolicy, source.times(), source.iterablePath(), source.itemVar(), source.indexVar(),
                null, null, null, source.inputMap(), source.outputMap(), null, null,
                null, null, source.extensions()
        );
    }

    CompiledNode createNode(
            String id,
            NodeType type,
            List<CompiledNode> children,
            CompiledNode body,
            CompiledNode condition,
            CompiledNode thenBranch,
            CompiledNode elseBranch,
            Map<String, CompiledNode> cases,
            CompiledNode defaultCase,
            CompiledNode catchBody,
            CompiledNode finallyBody,
            List<String> catchMatch,
            String catchAs,
            String componentCode,
            ComponentBinding componentBinding,
            Map<String, Object> config,
            ResiliencePolicy resilience,
            String whenMode,
            String failurePolicy,
            Object times,
            String iterablePath,
            String itemVar,
            String indexVar,
            String chainCode,
            String chainVersion,
            CompiledChain childChain,
            Map<String, String> inputMap,
            Map<String, String> outputMap,
            String haltStatus,
            String haltMessage,
            String language,
            ScriptReference scriptRef,
            Map<String, Object> extensions
    ) {
        Set<String> readPaths = new TreeSet<>();
        Set<String> writePaths = new TreeSet<>();
        if (componentBinding != null) {
            readPaths.addAll(componentBinding.contract().readPaths());
            writePaths.addAll(componentBinding.contract().writePaths());
        }
        addAccess(readPaths, writePaths, children);
        addAccess(readPaths, writePaths, body, condition, thenBranch, elseBranch, defaultCase,
                catchBody, finallyBody);
        addAccess(readPaths, writePaths, cases.values());
        if (inputMap != null) {
            readPaths.addAll(inputMap.values());
        }
        if (outputMap != null) {
            writePaths.addAll(outputMap.values());
        }
        if (iterablePath != null && !iterablePath.isBlank()) {
            readPaths.add(iterablePath.trim());
        }
        if (times instanceof String path && !path.isBlank()) {
            readPaths.add(path.trim());
        }
        return new CompiledNode(
                id, type, children, body, condition, thenBranch, elseBranch, cases, defaultCase,
                catchBody, finallyBody, catchMatch, catchAs, componentCode,
                componentBinding == null ? null : componentBinding.kind(),
                componentBinding == null ? null : componentBinding.component(),
                config, resilience, whenMode, failurePolicy, times, trimToNull(iterablePath),
                trimToNull(itemVar), trimToNull(indexVar), trimToNull(chainCode), trimToNull(chainVersion),
                childChain, inputMap, outputMap, haltStatus, haltMessage, trimToNull(language), scriptRef,
                extensions, readPaths, writePaths, null, null, null, null
        );
    }

    CompiledNode withConditionData(
            CompiledNode node,
            ConditionExpression expression,
            SwitchSelector selector,
            Map<String, Object> config
    ) {
        Set<String> readPaths = new TreeSet<>(node.readPaths());
        if (expression != null) {
            collectExpressionPaths(expression, readPaths);
        }
        if (selector != null && selector.kind() == SelectorKind.PATH) {
            readPaths.add(selector.value());
        }
        return new CompiledNode(
                node.sourceNodeId(), node.type(), node.children(), node.body(), node.condition(), node.thenBranch(),
                node.elseBranch(), node.cases(), node.defaultCase(), node.catchBody(), node.finallyBody(),
                node.catchMatch(), node.catchAs(), node.componentCode(), node.componentKind(), node.component(), config,
                node.resilience(), node.whenMode(), node.failurePolicy(), node.times(), node.iterablePath(),
                node.itemVar(), node.indexVar(), node.chainCode(), node.chainVersion(), node.childChain(),
                node.inputMap(), node.outputMap(), node.haltStatus(), node.haltMessage(), node.language(),
                node.scriptRef(), node.extensions(), readPaths, node.writePaths(), expression, selector,
                node.breakTargetId(), node.componentInvocation()
        );
    }

    CompiledNode withBreakTarget(CompiledNode node, String breakTargetId) {
        return new CompiledNode(
                node.sourceNodeId(), node.type(), node.children(), node.body(), node.condition(), node.thenBranch(),
                node.elseBranch(), node.cases(), node.defaultCase(), node.catchBody(), node.finallyBody(),
                node.catchMatch(), node.catchAs(), node.componentCode(), node.componentKind(), node.component(),
                node.config(), node.resilience(), node.whenMode(), node.failurePolicy(), node.times(),
                node.iterablePath(), node.itemVar(), node.indexVar(), node.chainCode(), node.chainVersion(),
                node.childChain(), node.inputMap(), node.outputMap(), node.haltStatus(), node.haltMessage(),
                node.language(), node.scriptRef(), node.extensions(), node.readPaths(), node.writePaths(),
                node.conditionExpression(), node.switchSelector(), breakTargetId, node.componentInvocation()
        );
    }

    private static void collectExpressionPaths(ConditionExpression expression, Set<String> paths) {
        if (expression.logic() == ConditionLogic.RULE) {
            paths.add(expression.rule().leftPath());
            if (expression.rule().rightPath() != null) {
                paths.add(expression.rule().rightPath());
            }
            return;
        }
        for (ConditionExpression child : expression.children()) {
            collectExpressionPaths(child, paths);
        }
    }

    private static String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static void addAccess(
            Set<String> readPaths,
            Set<String> writePaths,
            Collection<CompiledNode> nodes
    ) {
        for (CompiledNode node : nodes) {
            if (node != null) {
                readPaths.addAll(node.readPaths());
                writePaths.addAll(node.writePaths());
            }
        }
    }

    private static void addAccess(
            Set<String> readPaths,
            Set<String> writePaths,
            CompiledNode... nodes
    ) {
        for (CompiledNode node : nodes) {
            if (node != null) {
                readPaths.addAll(node.readPaths());
                writePaths.addAll(node.writePaths());
            }
        }
    }

    record ComponentBinding(
            String code,
            ComponentKind kind,
            ComponentContract contract,
            RuntimeComponent component
    ) {
    }
}
