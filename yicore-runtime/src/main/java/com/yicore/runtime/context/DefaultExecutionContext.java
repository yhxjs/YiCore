/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.context;

import com.yicore.runtime.value.PlainJsonValues;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

public final class DefaultExecutionContext implements ExecutionContext {
    private static final Set<String> BUILT_IN_NAMESPACES = Set.of("input", "vars", "output", "meta");
    private static final Set<String> WRITABLE_NAMESPACES = Set.of("vars", "output");

    private final Map<String, Object> values;
    private final Map<String, Deque<Scope>> scopes = new LinkedHashMap<>();
    private final BranchTracker branchTracker;

    public DefaultExecutionContext(
            Map<String, Object> input,
            Map<String, Object> variables,
            Map<String, Object> metadata
    ) {
        this(baseValues(input, variables, metadata), null);
    }

    private DefaultExecutionContext(Map<String, Object> values, BranchTracker branchTracker) {
        this.values = PlainJsonValues.mutableMapCopy(values);
        this.branchTracker = branchTracker;
    }

    public static DefaultExecutionContext branch(
            ContextSnapshot snapshot,
            String branchNodeId,
            int branchIndex
    ) {
        if (snapshot == null) {
            throw new IllegalArgumentException("Context snapshot must not be null");
        }
        return new DefaultExecutionContext(
                snapshot.mutableValues(),
                new BranchTracker(branchNodeId, branchIndex)
        );
    }

    @Override
    public Object get(String path) {
        ContextPath contextPath = ContextPath.parse(path);
        Object value = contextPath.get(readValues(contextPath.namespace()));
        return PlainJsonValues.immutableCopy(value);
    }

    @Override
    public <T> T get(String path, Class<T> type) {
        if (type == null) {
            throw new IllegalArgumentException("Context value type must not be null");
        }
        Object value = get(path);
        return value == null ? null : type.cast(value);
    }

    @Override
    public boolean contains(String path) {
        ContextPath contextPath = ContextPath.parse(path);
        return contextPath.contains(readValues(contextPath.namespace()));
    }

    @Override
    public void set(String path, Object value) {
        ContextPath contextPath = ContextPath.parse(path);
        Map<String, Object> writeValues = writableValues(contextPath);
        Object copiedValue = PlainJsonValues.mutableCopy(value);
        contextPath.set(writeValues, copiedValue);
        if (branchTracker != null && WRITABLE_NAMESPACES.contains(contextPath.namespace())) {
            branchTracker.writes.put(path, PlainJsonValues.immutableCopy(copiedValue));
        }
    }

    @Override
    public ContextSnapshot snapshot() {
        Map<String, Object> snapshotValues = PlainJsonValues.mutableMapCopy(values);
        for (Map.Entry<String, Deque<Scope>> entry : scopes.entrySet()) {
            Scope scope = entry.getValue().peek();
            if (scope != null) {
                snapshotValues.put(entry.getKey(), PlainJsonValues.mutableMapCopy(scope.values));
            }
        }
        return new ContextSnapshot(snapshotValues);
    }

    @Override
    public AutoCloseable pushScope(String namespace, Map<String, Object> scopeValues, boolean readOnly) {
        validateScopeNamespace(namespace);
        Scope scope = new Scope(PlainJsonValues.mutableMapCopy(scopeValues), readOnly);
        scopes.computeIfAbsent(namespace, ignored -> new ArrayDeque<>()).push(scope);
        return new ScopeHandle(namespace, scope);
    }

    @Override
    public Map<String, Object> output() {
        @SuppressWarnings("unchecked")
        Map<String, Object> output = (Map<String, Object>) values.get("output");
        return PlainJsonValues.immutableMapCopy(output);
    }

    public ContextPatch patch() {
        if (branchTracker == null) {
            throw new IllegalStateException("Only branch contexts produce patches");
        }
        return new ContextPatch(
                branchTracker.branchNodeId,
                branchTracker.branchIndex,
                branchTracker.writes
        );
    }

    public void commitWritableNamespaces(DefaultExecutionContext staged) {
        if (staged == null) {
            throw new IllegalArgumentException("Staged context must not be null");
        }
        Map<String, Object> stagedVars = PlainJsonValues.mutableMapCopy(namespace(staged.values, "vars"));
        Map<String, Object> stagedOutput = PlainJsonValues.mutableMapCopy(namespace(staged.values, "output"));
        Map<String, Object> stagedBranchWrites = null;
        if (branchTracker != null) {
            if (staged.branchTracker == null) {
                throw new IllegalArgumentException("Staged context must track branch writes");
            }
            stagedBranchWrites = PlainJsonValues.mutableMapCopy(staged.branchTracker.writes);
        }
        values.put("vars", stagedVars);
        values.put("output", stagedOutput);
        if (stagedBranchWrites != null) {
            branchTracker.writes.putAll(stagedBranchWrites);
        }
    }

    void applyWritableNamespaces(DefaultExecutionContext staged, Set<String> writtenPaths) {
        values.put("vars", PlainJsonValues.mutableCopy(staged.values.get("vars")));
        values.put("output", PlainJsonValues.mutableCopy(staged.values.get("output")));
        if (branchTracker != null) {
            for (String path : writtenPaths) {
                branchTracker.writes.put(path, PlainJsonValues.immutableCopy(staged.get(path)));
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> namespace(Map<String, Object> source, String name) {
        return (Map<String, Object>) source.get(name);
    }

    private Map<String, Object> readValues(String namespace) {
        Deque<Scope> namespaceScopes = scopes.get(namespace);
        if (namespaceScopes == null || namespaceScopes.isEmpty()) {
            return values;
        }
        Map<String, Object> overlay = new LinkedHashMap<>();
        overlay.put(namespace, namespaceScopes.peek().values);
        return overlay;
    }

    private Map<String, Object> writableValues(ContextPath path) {
        Deque<Scope> namespaceScopes = scopes.get(path.namespace());
        Scope scope = namespaceScopes == null ? null : namespaceScopes.peek();
        if (scope != null) {
            if (scope.readOnly) {
                throw new IllegalArgumentException("Context namespace is read-only: " + path.namespace());
            }
            if (path.size() < 2) {
                throw new IllegalArgumentException("Context path is not writable: " + path.namespace());
            }
            Map<String, Object> overlay = new LinkedHashMap<>();
            overlay.put(path.namespace(), scope.values);
            return overlay;
        }
        if (!WRITABLE_NAMESPACES.contains(path.namespace()) || path.size() < 2) {
            throw new IllegalArgumentException("Context path is not writable: " + path.namespace());
        }
        return values;
    }

    private static void validateScopeNamespace(String namespace) {
        if (namespace == null || namespace.isBlank() || namespace.contains(".")) {
            throw new IllegalArgumentException("Scope namespace must be one non-blank segment");
        }
        if (BUILT_IN_NAMESPACES.contains(namespace)) {
            throw new IllegalArgumentException("Built-in context namespace cannot be scoped: " + namespace);
        }
    }

    private static Map<String, Object> baseValues(
            Map<String, Object> input,
            Map<String, Object> variables,
            Map<String, Object> metadata
    ) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("input", input == null ? Map.of() : input);
        values.put("vars", variables == null ? Map.of() : variables);
        values.put("output", Map.of());
        values.put("meta", metadata == null ? Map.of() : metadata);
        return values;
    }

    private final class ScopeHandle implements AutoCloseable {
        private final String namespace;
        private final Scope scope;
        private boolean closed;

        private ScopeHandle(String namespace, Scope scope) {
            this.namespace = namespace;
            this.scope = scope;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            Deque<Scope> namespaceScopes = scopes.get(namespace);
            if (namespaceScopes == null) {
                return;
            }
            namespaceScopes.removeFirstOccurrence(scope);
            if (namespaceScopes.isEmpty()) {
                scopes.remove(namespace);
            }
        }
    }

    private static final class Scope {
        private final Map<String, Object> values;
        private final boolean readOnly;

        private Scope(Map<String, Object> values, boolean readOnly) {
            this.values = values;
            this.readOnly = readOnly;
        }
    }

    private static final class BranchTracker {
        private final String branchNodeId;
        private final int branchIndex;
        private final Map<String, Object> writes = new LinkedHashMap<>();

        private BranchTracker(String branchNodeId, int branchIndex) {
            if (branchNodeId == null || branchNodeId.isBlank()) {
                throw new IllegalArgumentException("Branch node ID must not be blank");
            }
            if (branchIndex < 0) {
                throw new IllegalArgumentException("Branch index must not be negative");
            }
            this.branchNodeId = branchNodeId;
            this.branchIndex = branchIndex;
        }
    }
}
