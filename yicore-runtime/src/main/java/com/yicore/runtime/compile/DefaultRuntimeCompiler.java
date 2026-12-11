/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.compile;

import com.yicore.runtime.component.ComponentRegistry;
import com.yicore.runtime.context.ContextMergeStrategyRegistry;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.error.RuntimeFailure;
import com.yicore.runtime.ir.ChainDefinition;
import com.yicore.runtime.ir.ExecutionLimits;
import com.yicore.runtime.ir.IrDocument;
import com.yicore.runtime.ir.NodeDefinition;
import com.yicore.runtime.ir.NodeType;
import com.yicore.runtime.ir.UiMetadata;
import com.yicore.runtime.ir.VariableDefinition;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static com.yicore.runtime.compile.CompilerValidationSupport.failure;
import static com.yicore.runtime.compile.CompilerValidationSupport.hasHandlers;
import static com.yicore.runtime.compile.CompilerValidationSupport.immutableVariables;
import static com.yicore.runtime.compile.CompilerValidationSupport.rejectUnexpectedFields;
import static com.yicore.runtime.compile.CompilerValidationSupport.require;
import static com.yicore.runtime.compile.CompilerValidationSupport.requireText;
import static com.yicore.runtime.compile.CompilerValidationSupport.snapshotComponents;
import static com.yicore.runtime.compile.CompilerValidationSupport.stripHandlers;
import static com.yicore.runtime.compile.CompilerValidationSupport.trimToNull;
import static com.yicore.runtime.compile.CompilerValidationSupport.validateDocument;
import static com.yicore.runtime.compile.CompilerValidationSupport.validateHandlerShape;
import static com.yicore.runtime.compile.CompilerValidationSupport.validateLimits;
import static com.yicore.runtime.compile.CompilerValidationSupport.validateResilience;

public final class DefaultRuntimeCompiler implements RuntimeCompiler {
    private static final String SCHEMA_VERSION = "1.1";

    private final ComponentRegistry components;
    private final ChainDefinitionResolver resolver;
    private final SemanticHasher semanticHasher;
    private final ContextMergeStrategyRegistry mergeStrategies;
    private final CompiledNodeFactory nodeFactory;
    private final TerminalNodeCompiler terminalNodes;
    private final NodeCompileHandlerRegistry handlers;

    public DefaultRuntimeCompiler(ComponentRegistry components, ChainDefinitionResolver resolver) {
        this(components, resolver, new SemanticHasher(), ContextMergeStrategyRegistry.empty());
    }

    public DefaultRuntimeCompiler(
            ComponentRegistry components,
            ChainDefinitionResolver resolver,
            SemanticHasher semanticHasher
    ) {
        this(components, resolver, semanticHasher, ContextMergeStrategyRegistry.empty());
    }

    public DefaultRuntimeCompiler(
            ComponentRegistry components,
            ChainDefinitionResolver resolver,
            ContextMergeStrategyRegistry mergeStrategies
    ) {
        this(components, resolver, new SemanticHasher(), mergeStrategies);
    }

    public DefaultRuntimeCompiler(
            ComponentRegistry components,
            ChainDefinitionResolver resolver,
            SemanticHasher semanticHasher,
            ContextMergeStrategyRegistry mergeStrategies
    ) {
        this(components, resolver, semanticHasher, mergeStrategies,
                new NodeCompileHandlerRegistry(BuiltInNodeCompileHandlers.handlers()));
    }

    DefaultRuntimeCompiler(
            ComponentRegistry components,
            ChainDefinitionResolver resolver,
            SemanticHasher semanticHasher,
            ContextMergeStrategyRegistry mergeStrategies,
            NodeCompileHandlerRegistry handlers
    ) {
        this.components = Objects.requireNonNull(components, "components");
        this.resolver = Objects.requireNonNull(resolver, "resolver");
        this.semanticHasher = Objects.requireNonNull(semanticHasher, "semanticHasher");
        this.mergeStrategies = Objects.requireNonNull(mergeStrategies, "mergeStrategies");
        this.nodeFactory = new CompiledNodeFactory();
        this.terminalNodes = new TerminalNodeCompiler(nodeFactory);
        this.handlers = Objects.requireNonNull(handlers, "handlers");
    }

    @Override
    public CompiledChain compile(ChainDefinition definition) {
        if (definition == null) {
            throw failure(ErrorCodes.COMPILE_SCHEMA, "Chain definition is required", null);
        }
        return compile(new IrDocument(SCHEMA_VERSION, definition, ExecutionLimits.defaults(), UiMetadata.empty()));
    }

    @Override
    public CompiledChain compile(IrDocument document) {
        try {
            Map<String, CompiledNodeFactory.ComponentBinding> componentSnapshots = snapshotComponents(components);
            return compileDocument(document, new ArrayDeque<>(), 0, null, componentSnapshots);
        } catch (CompileException exception) {
            throw exception;
        } catch (RuntimeFailure exception) {
            throw failure(ErrorCodes.COMPILE_REFERENCE, "Unable to resolve compile-time reference", null, exception);
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw failure(ErrorCodes.COMPILE_SCHEMA, "Invalid YiCore IR document", null, exception);
        }
    }

    private CompiledChain compileDocument(
            IrDocument document,
            Deque<ChainKey> stack,
            int childDepth,
            ExecutionLimits rootLimits,
            Map<String, CompiledNodeFactory.ComponentBinding> componentSnapshots
    ) {
        validateDocument(document, mergeStrategies);
        ExecutionLimits limits = rootLimits == null ? document.limits() : rootLimits;
        validateLimits(document.limits());
        ChainDefinition definition = document.chain();
        ChainKey key = new ChainKey(definition.code(), definition.version());
        if (stack.contains(key)) {
            throw failure(ErrorCodes.COMPILE_CYCLE,
                    "Child chain cycle detected at '" + key + "'", null);
        }
        if (childDepth > limits.maxDepth()) {
            throw failure(ErrorCodes.COMPILE_REFERENCE,
                    "Child chain depth exceeds requested maximum", null);
        }

        stack.addLast(key);
        try {
            CompileState state = new CompileState(
                    definition.variables(), limits, stack, childDepth, componentSnapshots);
            CompiledNode root = compileNode(definition.root(), state, null);
            CompiledChain unhashed = new CompiledChain(
                    definition.code(), definition.name(), definition.version(), root,
                    immutableVariables(definition.variables()), document.limits(), ""
            );
            return unhashed.withSemanticHash(semanticHasher.hash(unhashed));
        } finally {
            stack.removeLast();
        }
    }

    private CompiledNode compileNode(NodeDefinition source, CompileState state, String loopTargetId) {
        require(source != null, ErrorCodes.COMPILE_SCHEMA, "Node is required", null);
        String id = requireText(source.id(), ErrorCodes.COMPILE_SCHEMA, "Node id is required", null);
        require(state.nodeIds().add(id), ErrorCodes.COMPILE_SCHEMA, "Duplicate node id '" + id + "'", id);
        require(source.type() != null, ErrorCodes.COMPILE_SCHEMA, "Node type is required", id);

        if (hasHandlers(source) && source.type() != NodeType.TRY) {
            validateHandlerShape(source.catchBody(), source.catchMatch(), source.catchAs(), source.finallyBody(), id);
            NodeDefinition stripped = stripHandlers(source);
            CompiledNode body = compileNodeBodyWithoutRegistering(stripped, state, loopTargetId);
            CompiledNode catchBody = compileOptional(source.catchBody(), state, loopTargetId);
            CompiledNode finallyBody = compileOptional(source.finallyBody(), state, loopTargetId);
            return nodeFactory.createNode(
                    id, NodeType.TRY, List.of(), body, null, null, null, Map.of(), null,
                    catchBody, finallyBody, source.catchMatch(), trimToNull(source.catchAs()), null,
                    null, Map.of(), null, null, null, null, null, null, null, null, null,
                    null, Map.of(), Map.of(), null, null, null, null, Map.of()
            );
        }
        return compileNodeBodyWithoutRegistering(source, state, loopTargetId);
    }

    private CompiledNode compileNodeBodyWithoutRegistering(
            NodeDefinition source,
            CompileState state,
            String loopTargetId
    ) {
        String id = source.id().trim();
        rejectUnexpectedFields(source, id);
        validateResilience(source.resilience(), id);
        return handlers.handler(source.type()).compile(source, new DefaultNodeCompileContext(state, loopTargetId));
    }

    private CompiledNode resolveComponent(NodeDefinition source, CompileState state) {
        var reference = source.componentRef();
        String code = requireText(reference.code(), ErrorCodes.COMPILE_REFERENCE, "Component code is required", source.id());
        String version = requireText(reference.version(), ErrorCodes.COMPILE_REFERENCE, "Fixed component version is required", source.id());
        ComponentDefinition definition = resolver.resolveComponent(code, version);
        require(definition != null && code.equals(definition.contract().code()) && version.equals(definition.contract().version()),
                ErrorCodes.COMPILE_REFERENCE, "Component version is unavailable", source.id());
        for (String target : source.inputMap().keySet()) {
            require(definition.contract().input().propertyNames().contains(target), ErrorCodes.COMPILE_SCHEMA,
                    "Bind a declared component input field", source.id());
        }
        for (String key : source.outputMap().keySet()) {
            require(key.equals("output") || definition.contract().output().propertyNames().contains(key),
                    ErrorCodes.COMPILE_SCHEMA, "Map a declared component output field", source.id());
        }
        CompiledChain child = compileDocument(definition.implementation(), state.stack(), state.childDepth() + 1,
                state.limits(), state.componentSnapshots());
        return nodeFactory.createComponentReference(source, child, definition.contract());
    }

    private List<CompiledNode> compileChildren(
            List<NodeDefinition> children,
            CompileState state,
            String loopTargetId
    ) {
        List<CompiledNode> compiled = new ArrayList<>(children.size());
        for (NodeDefinition child : children) {
            compiled.add(compileNode(child, state, loopTargetId));
        }
        return List.copyOf(compiled);
    }

    private CompiledNode compileOptional(NodeDefinition node, CompileState state, String loopTargetId) {
        return node == null ? null : compileNode(node, state, loopTargetId);
    }

    private CompiledNode requireBody(NodeDefinition source, CompileState state, String loopTargetId) {
        require(source.body() != null, ErrorCodes.COMPILE_SCHEMA,
                source.type() + " requires body", source.id());
        return compileNode(source.body(), state, loopTargetId);
    }

    private record ChainKey(String code, String version) {
        @Override
        public String toString() {
            return code + "@" + version;
        }
    }

    private record CompileState(
            Map<String, VariableDefinition> variables,
            ExecutionLimits limits,
            Deque<ChainKey> stack,
            int childDepth,
            Map<String, CompiledNodeFactory.ComponentBinding> componentSnapshots,
            Set<String> nodeIds
    ) {
        private CompileState(
                List<VariableDefinition> variables,
                ExecutionLimits limits,
                Deque<ChainKey> stack,
                int childDepth,
                Map<String, CompiledNodeFactory.ComponentBinding> componentSnapshots
        ) {
            this(indexVariables(variables), limits, stack, childDepth, componentSnapshots, new LinkedHashSet<>());
        }

        private static Map<String, VariableDefinition> indexVariables(List<VariableDefinition> variables) {
            Map<String, VariableDefinition> indexed = new HashMap<>();
            for (VariableDefinition variable : variables) {
                indexed.put(variable.path().trim(), variable);
            }
            return Collections.unmodifiableMap(indexed);
        }
    }

    private final class DefaultNodeCompileContext implements NodeCompileContext {
        private final CompileState state;
        private final String loopTargetId;

        private DefaultNodeCompileContext(CompileState state, String loopTargetId) {
            this.state = state;
            this.loopTargetId = loopTargetId;
        }

        @Override
        public String loopTargetId() {
            return loopTargetId;
        }

        @Override
        public CompiledNode compile(NodeDefinition source) {
            return compileNode(source, state, loopTargetId);
        }

        @Override
        public CompiledNode compileWithLoopTarget(NodeDefinition source, String targetId) {
            return compileNode(source, state, targetId);
        }

        @Override
        public CompiledNode compileOptional(NodeDefinition source) {
            return DefaultRuntimeCompiler.this.compileOptional(source, state, loopTargetId);
        }

        @Override
        public List<CompiledNode> compileChildren(List<NodeDefinition> children) {
            return DefaultRuntimeCompiler.this.compileChildren(children, state, loopTargetId);
        }

        @Override
        public CompiledNode requireBody(NodeDefinition source, String targetId) {
            return DefaultRuntimeCompiler.this.requireBody(source, state, targetId);
        }

        @Override
        public Map<String, CompiledNodeFactory.ComponentBinding> componentSnapshots() {
            return state.componentSnapshots();
        }

        @Override
        public Map<String, VariableDefinition> variables() {
            return state.variables();
        }

        @Override
        public CompiledNodeFactory nodeFactory() {
            return nodeFactory;
        }

        @Override
        public TerminalNodeCompiler terminalNodes() {
            return terminalNodes;
        }

        @Override
        public CompiledNode resolveComponent(NodeDefinition source) {
            return DefaultRuntimeCompiler.this.resolveComponent(source, state);
        }

        @Override
        public CompileException failure(String code, String message, String nodeId) {
            return CompilerValidationSupport.failure(code, message, nodeId);
        }
    }
}
