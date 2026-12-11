/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.budget.CancellationSource;
import com.yicore.runtime.budget.CancellationToken;
import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.compile.DefaultRuntimeCompiler;
import com.yicore.runtime.component.ComponentContract;
import com.yicore.runtime.component.ComponentKind;
import com.yicore.runtime.component.ComponentRequest;
import com.yicore.runtime.component.ComponentResult;
import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.component.RuntimeComponent;
import com.yicore.runtime.ir.ChainDefinition;
import com.yicore.runtime.ir.ExecutionLimits;
import com.yicore.runtime.ir.IrDocument;
import com.yicore.runtime.ir.MergePolicy;
import com.yicore.runtime.ir.NodeDefinition;
import com.yicore.runtime.ir.NodeType;
import com.yicore.runtime.ir.UiMetadata;
import com.yicore.runtime.ir.VariableDefinition;
import com.yicore.runtime.ir.VariableDirection;
import com.yicore.runtime.trace.TraceSink;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertTrue;

final class WhenTestSupport {
    private static final Instant NOW = Instant.parse("2026-07-29T00:00:00Z");

    private WhenTestSupport() {
    }

    static MutableComponentRegistry registry(RuntimeComponent... components) {
        MutableComponentRegistry registry = new MutableComponentRegistry();
        for (RuntimeComponent component : components) {
            registry.register(component);
        }
        return registry;
    }

    static RuntimeComponent action(String code, Execution execution) {
        return action(code, Set.of(), execution);
    }

    static RuntimeComponent action(String code, Set<String> writePaths, Execution execution) {
        return new RuntimeComponent() {
            @Override
            public String code() {
                return code;
            }

            @Override
            public ComponentKind kind() {
                return ComponentKind.ACTION;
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

    static TreeChainRuntime runtime(MutableComponentRegistry components) {
        return new TreeChainRuntime(
                new DefaultRuntimeCompiler(components, (code, version) -> null),
                components,
                null,
                () -> "when-execution"
        );
    }

    static CompiledChain compile(
            MutableComponentRegistry components,
            NodeDefinition root,
            List<VariableDefinition> variables,
            ExecutionLimits limits
    ) {
        return new DefaultRuntimeCompiler(components, (code, version) -> null).compile(new IrDocument(
                "1.1",
                new ChainDefinition("when-chain", "WHEN Chain", "1", root, variables),
                limits == null ? ExecutionLimits.defaults() : limits,
                UiMetadata.empty()
        ));
    }

    static CompiledChain compile(MutableComponentRegistry components, NodeDefinition root) {
        return compile(components, root, List.of(), ExecutionLimits.defaults());
    }

    static ExecutionOptions options() {
        return options(null, TraceSink.noop(), new CancellationSource());
    }

    static ExecutionOptions options(Executor executor, TraceSink traceSink, CancellationSource cancellation) {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        return new ExecutionOptions(null, traceSink, cancellation, clock, executor, null);
    }

    static ExecutionLimits limitsWithParallelism(int maxParallelism) {
        ExecutionLimits defaults = ExecutionLimits.defaults();
        return new ExecutionLimits(
                defaults.timeoutMs(), defaults.maxIterations(), maxParallelism, defaults.maxDepth(),
                defaults.maxNodeExecutions(), defaults.maxContextBytes()
        );
    }

    static VariableDefinition variable(String path, MergePolicy policy) {
        VariableDirection direction = path.startsWith("input.")
                ? VariableDirection.INPUT
                : path.startsWith("output.") ? VariableDirection.OUTPUT : VariableDirection.LOCAL;
        return new VariableDefinition(
                path, "json", direction, false, null, policy, null, null);
    }

    static NodeDefinition whenNode(
            String id,
            String mode,
            String failurePolicy,
            NodeDefinition... children
    ) {
        return node(id, NodeType.WHEN, List.of(children), null, null, mode, failurePolicy);
    }

    static NodeDefinition thenNode(String id, NodeDefinition... children) {
        return node(id, NodeType.THEN, List.of(children), null, null, null, null);
    }

    static NodeDefinition componentNode(String id, String component) {
        return node(id, NodeType.COMPONENT, List.of(), null, component, null, null);
    }

    private static NodeDefinition node(
            String id,
            NodeType type,
            List<NodeDefinition> children,
            NodeDefinition body,
            String component,
            String whenMode,
            String failurePolicy
    ) {
        return new NodeDefinition(
                id, type, null, children, body, null, null, null, Map.of(), null,
                null, null, List.of(), null, component, Map.of(), null, whenMode,
                failurePolicy, null, null, null, null, Map.of(), Map.of(),
                null, null, null, null, Map.of(), null
        );
    }

    static void await(CountDownLatch latch) throws InterruptedException {
        assertTrue(latch.await(5, TimeUnit.SECONDS), "timed out waiting for deterministic test coordination");
    }

    static void awaitCancellation(CancellationToken token, String nodeId) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!token.isCancelled() && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
        assertTrue(token.isCancelled(), "branch cancellation was not requested");
        token.throwIfCancelled(nodeId);
    }

    @FunctionalInterface
    interface Execution {
        ComponentResult execute(ComponentRequest request) throws Exception;
    }

    static final class MutableClock extends Clock {
        private final AtomicReference<Instant> instant = new AtomicReference<>(NOW);

        void advance(Duration duration) {
            instant.updateAndGet(current -> current.plus(duration));
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant.get();
        }
    }
}
