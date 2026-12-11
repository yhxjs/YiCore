/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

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
import com.yicore.runtime.component.VoidResult;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.ir.ChainDefinition;
import com.yicore.runtime.ir.ExecutionLimits;
import com.yicore.runtime.ir.NodeDefinition;
import com.yicore.runtime.ir.NodeType;
import com.yicore.runtime.ir.VariableDirection;
import com.yicore.runtime.trace.InMemoryTraceSink;
import com.yicore.runtime.trace.TraceEvent;
import com.yicore.runtime.trace.TraceEventType;
import com.yicore.runtime.trace.TraceSink;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TreeChainRuntimeThenTest {
    private static final Instant NOW = Instant.parse("2026-07-28T10:00:00Z");

    @ParameterizedTest(name = "{0}")
    @MethodSource("lifecycleCases")
    void returnedResultsAlwaysHaveOneConsistentCompleteLifecycle(LifecycleCase lifecycleCase) {
        List<TraceEvent> external = new ArrayList<>();

        ExecutionResult result = lifecycleCase.execute().apply(external);

        assertEquals(lifecycleCase.expectedStatus(), result.status());
        assertEquals(lifecycleCase.expectedErrorCode(), result.error() == null ? null : result.error().code());
        assertLifecycleMatchesResult(result, external);
    }

    private static Stream<LifecycleCase> lifecycleCases() {
        return Stream.of(
                new LifecycleCase("succeeded", ExecutionStatus.SUCCEEDED, null, external ->
                        executeCase(component("noop", request -> VoidResult.INSTANCE),
                                componentNode("root", "noop", Map.of(), Map.of()),
                                new CancellationSource(), Clock.fixed(NOW, ZoneOffset.UTC), external)),
                new LifecycleCase("failed component", ExecutionStatus.FAILED, ErrorCodes.COMPONENT_FAILED, external ->
                        executeCase(component("fail", request -> { throw new IllegalStateException("secret"); }),
                                componentNode("root", "fail", Map.of(), Map.of()),
                                new CancellationSource(), Clock.fixed(NOW, ZoneOffset.UTC), external)),
                new LifecycleCase("pre-cancelled", ExecutionStatus.CANCELLED, ErrorCodes.RUNTIME_CANCELLED, external -> {
                    CancellationSource cancellation = new CancellationSource();
                    cancellation.cancel("cancelled");
                    return executeCase(component("noop", request -> VoidResult.INSTANCE),
                            componentNode("root", "noop", Map.of(), Map.of()),
                            cancellation, Clock.fixed(NOW, ZoneOffset.UTC), external);
                }),
                new LifecycleCase("deadline timeout", ExecutionStatus.TIMED_OUT, ErrorCodes.RUNTIME_TIMEOUT, external ->
                        executeTimeoutCase(external)),
                new LifecycleCase("halted", ExecutionStatus.HALTED, null, external ->
                        executeCase(component("halt", request -> { throw new HaltSignal(true, "halted"); }),
                                componentNode("root", "halt", Map.of(), Map.of()),
                                new CancellationSource(), Clock.fixed(NOW, ZoneOffset.UTC), external)),
                new LifecycleCase("recoverable internal", ExecutionStatus.FAILED, ErrorCodes.RUNTIME_INTERNAL, external ->
                        executeWithSupplierAssertion(external)),
                new LifecycleCase("unsupported", ExecutionStatus.FAILED, ErrorCodes.RUNTIME_INTERNAL,
                        TreeChainRuntimeThenTest::executeUnsupportedCase)
        );
    }

    @Test
    void providedExecutionIdBypassesSupplierAndPropagatesToEveryTraceEvent() {
        AtomicInteger supplierCalls = new AtomicInteger();
        MutableComponentRegistry components = new MutableComponentRegistry();
        DefaultRuntimeCompiler compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        TreeChainRuntime runtime = new TreeChainRuntime(
                compiler,
                components,
                () -> {
                    supplierCalls.incrementAndGet();
                    return "generated";
                }
        );
        CompiledChain chain = compiler.compile(definition(thenNode("root")));

        ExecutionResult result = runtime.execute(
                chain,
                Map.of(),
                options(TraceSink.noop()).withExecutionId("trace-42")
        );

        assertEquals("trace-42", result.executionId());
        assertEquals(0, supplierCalls.get());
        assertTrue(result.trace().stream().allMatch(event -> "trace-42".equals(event.executionId())));
    }

    @Test
    void missingExecutionIdCallsSupplierExactlyOnceForTheWholeExecution() {
        AtomicInteger supplierCalls = new AtomicInteger();
        MutableComponentRegistry components = new MutableComponentRegistry();
        DefaultRuntimeCompiler compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        TreeChainRuntime runtime = new TreeChainRuntime(
                compiler,
                components,
                () -> "generated-" + supplierCalls.incrementAndGet()
        );
        CompiledChain chain = compiler.compile(definition(thenNode("root")));

        ExecutionResult result = runtime.execute(chain, Map.of(), options(TraceSink.noop()));

        assertEquals("generated-1", result.executionId());
        assertEquals(1, supplierCalls.get());
        assertTrue(result.trace().stream().allMatch(event -> "generated-1".equals(event.executionId())));
    }

    private static ExecutionResult executeCase(
            RuntimeComponent component,
            NodeDefinition root,
            CancellationSource cancellation,
            Clock clock,
            List<TraceEvent> external
    ) {
        MutableComponentRegistry components = component == null ? new MutableComponentRegistry() : registry(component);
        var compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        TreeChainRuntime runtime = new TreeChainRuntime(compiler, components, () -> "execution-1");
        CompiledChain chain = compiler.compile(definition(root));
        return runtime.execute(chain, Map.of(), new ExecutionOptions(
                null,
                external::add, cancellation, clock, null, null));
    }

    private static ExecutionResult executeTimeoutCase(List<TraceEvent> external) {
        MutableComponentRegistry components = registry(component("noop", request -> VoidResult.INSTANCE));
        var compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        TreeChainRuntime runtime = new TreeChainRuntime(compiler, components, () -> "execution-1");
        CompiledChain compiled = compiler.compile(definition(componentNode("root", "noop", Map.of(), Map.of())));
        CompiledChain chain = new CompiledChain(
                compiled.code(), compiled.name(), compiled.version(), compiled.root(), compiled.variables(),
                new ExecutionLimits(1, 10, 1, 10, 10, 1024), compiled.semanticHash());
        return runtime.execute(chain, Map.of(), new ExecutionOptions(
                null,
                external::add, new CancellationSource(), new AdvancingClock(NOW, 3), null, null));
    }

    private static ExecutionResult executeUnsupportedCase(List<TraceEvent> external) {
        MutableComponentRegistry components = new MutableComponentRegistry();
        var compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        TreeChainRuntime runtime = new TreeChainRuntime(compiler, components, () -> "execution-1");
        CompiledChain valid = compiler.compile(definition(thenNode("valid")));
        com.yicore.runtime.compile.CompiledNode unsupported = new com.yicore.runtime.compile.CompiledNode(
                "root", null, List.of(), null, null, null, null, Map.of(), null, null, null,
                List.of(), null, null, null, null, Map.of(), null, null, null, null, null, null, null,
                null, null, null, Map.of(), Map.of(), null, null, null, null, Map.of(), Set.of(), Set.of(),
                null, null, null, null);
        CompiledChain chain = new CompiledChain(
                valid.code(), valid.name(), valid.version(), unsupported, valid.variables(), valid.limits(),
                valid.semanticHash());
        return runtime.execute(chain, Map.of(), options(external::add));
    }

    private static ExecutionResult executeWithSupplierAssertion(List<TraceEvent> external) {
        MutableComponentRegistry components = new MutableComponentRegistry();
        var compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        TreeChainRuntime runtime = new TreeChainRuntime(compiler, components, () -> {
            throw new AssertionError("secret");
        });
        return runtime.execute(compiler.compile(definition(thenNode("root"))), Map.of(),
                options(external::add));
    }

    private record LifecycleCase(
            String name,
            ExecutionStatus expectedStatus,
            String expectedErrorCode,
            Function<List<TraceEvent>, ExecutionResult> execute
    ) {
        @Override
        public String toString() {
            return name;
        }
    }

    @Test
    void initialContextOverLimitFailsBeforeFirstComponent() {
        AtomicInteger calls = new AtomicInteger();
        MutableComponentRegistry components = registry(component("noop", request -> {
            calls.incrementAndGet();
            return VoidResult.INSTANCE;
        }));
        var compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        TreeChainRuntime runtime = new TreeChainRuntime(compiler, components, () -> "execution-1");
        CompiledChain chain = compiler.compile(definition(componentNode("root", "noop", Map.of(), Map.of())));
        ExecutionLimits defaults = ExecutionLimits.defaults();
        ExecutionLimits tiny = new ExecutionLimits(
                defaults.timeoutMs(), defaults.maxIterations(), defaults.maxParallelism(), defaults.maxDepth(),
                defaults.maxNodeExecutions(), 300);
        ExecutionOptions options = new ExecutionOptions(
                null,
                TraceSink.noop(), new CancellationSource(), Clock.fixed(NOW, ZoneOffset.UTC), null, tiny);

        ExecutionResult result = runtime.execute(chain, Map.of("large", "x".repeat(2_000)), options);

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.RUNTIME_CONTEXT_LIMIT, result.error().code());
        assertEquals(null, result.error().nodeId());
        assertEquals(0, calls.get());
        assertEquals(0, count(result.trace(), TraceEventType.NODE_STARTED));
    }

    @Test
    void executionIdSupplierAssertionErrorReturnsSanitizedInternalLifecycle() {
        MutableComponentRegistry components = new MutableComponentRegistry();
        var compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        TreeChainRuntime runtime = new TreeChainRuntime(compiler, components, () -> {
            throw new AssertionError("supplier secret");
        });
        CompiledChain chain = compiler.compile(definition(thenNode("root")));

        ExecutionResult result = runtime.execute(chain, Map.of(), options(TraceSink.noop()));

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.RUNTIME_INTERNAL, result.error().code());
        assertEquals("Runtime execution failed", result.error().message());
        assertLifecycleMatchesResult(result, null);
    }

    @Test
    void clockAssertionErrorReturnsSanitizedInternalLifecycleWithoutFalseSuccess() {
        MutableComponentRegistry components = new MutableComponentRegistry();
        var compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        TreeChainRuntime runtime = new TreeChainRuntime(compiler, components, () -> "execution-1");
        CompiledChain chain = compiler.compile(definition(thenNode("root")));
        Clock brokenClock = new Clock() {
            @Override
            public java.time.ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                throw new AssertionError("clock secret");
            }
        };
        ExecutionOptions options = new ExecutionOptions(
                null,
                TraceSink.noop(), new CancellationSource(), brokenClock, null, null);

        ExecutionResult result = runtime.execute(chain, Map.of(), options);

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.RUNTIME_INTERNAL, result.error().code());
        assertLifecycleMatchesResult(result, null);
    }

    @Test
    void componentAssertionErrorReturnsComponentFailureAndFailedFinish() {
        MutableComponentRegistry components = registry(component("assert", request -> {
            throw new AssertionError("component secret");
        }));
        var compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        TreeChainRuntime runtime = new TreeChainRuntime(compiler, components, () -> "execution-1");
        CompiledChain chain = compiler.compile(definition(componentNode("root", "assert", Map.of(), Map.of())));

        ExecutionResult result = runtime.execute(chain, Map.of(), options(TraceSink.noop()));

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.COMPONENT_FAILED, result.error().code());
        assertLifecycleMatchesResult(result, null);
    }

    @Test
    void fatalJvmErrorIsRethrownWithoutSuccessfulChainFinish() {
        MutableComponentRegistry components = registry(component("fatal", request -> {
            throw new OutOfMemoryError("fatal");
        }));
        var compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        TreeChainRuntime runtime = new TreeChainRuntime(compiler, components, () -> "execution-1");
        CompiledChain chain = compiler.compile(definition(componentNode("root", "fatal", Map.of(), Map.of())));
        List<TraceEvent> external = new ArrayList<>();

        assertThrows(OutOfMemoryError.class,
                () -> runtime.execute(chain, Map.of(), options(external::add)));

        assertFalse(external.stream()
                .filter(event -> event.type() == TraceEventType.CHAIN_FINISHED)
                .anyMatch(event -> ExecutionStatus.SUCCEEDED.name().equals(event.details().get("status"))));
    }

    @Test
    void compileDelegatesToRuntimeCompiler() {
        MutableComponentRegistry components = new MutableComponentRegistry();
        RuntimeComponent noop = component("noop", request -> VoidResult.INSTANCE);
        components.register(noop);
        var compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        ChainRuntime runtime = new TreeChainRuntime(compiler, components, () -> "execution-1");
        ChainDefinition definition = definition(componentNode("root", "noop", Map.of(), Map.of()));

        CompiledChain compiled = runtime.compile(definition);

        assertEquals("chain", compiled.code());
        assertEquals("root", compiled.root().sourceNodeId());
    }

    @Test
    void callerInputRemainsOwnedAndUnchanged() {
        List<Object> nested = new ArrayList<>(List.of("before"));
        Map<String, Object> input = new java.util.LinkedHashMap<>();
        input.put("nested", nested);
        MutableComponentRegistry components = registry(component("read", request -> {
            assertEquals(List.of("before"), request.input().get("input.nested"));
            return VoidResult.INSTANCE;
        }));
        var compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        TreeChainRuntime runtime = new TreeChainRuntime(compiler, components, () -> "execution-1");
        CompiledChain chain = compiler.compile(definition(componentNode("root", "read", Map.of(), Map.of())));

        ExecutionResult result = runtime.execute(chain, input, options(TraceSink.noop()));
        nested.set(0, "after");
        input.put("late", true);

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(Map.of(), result.output());
    }

    @Test
    void resultDurationMatchesFinishedTraceDuration() {
        MutableComponentRegistry components = new MutableComponentRegistry();
        var compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        TreeChainRuntime runtime = new TreeChainRuntime(compiler, components, () -> "execution-1");
        CompiledChain chain = compiler.compile(definition(thenNode("root")));

        ExecutionResult result = runtime.execute(chain, Map.of(), options(TraceSink.noop()));
        TraceEvent finished = result.trace().getLast();

        assertEquals(finished.durationMs(), result.durationMs());
    }

    @Test
    void defaultConstructorUsesUuidExecutionId() {
        MutableComponentRegistry components = new MutableComponentRegistry();
        var compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        TreeChainRuntime runtime = new TreeChainRuntime(compiler, components);
        CompiledChain chain = compiler.compile(definition(thenNode("root")));

        ExecutionResult result = runtime.execute(chain, Map.of(), options(TraceSink.noop()));

        assertEquals(java.util.UUID.fromString(result.executionId()).toString(), result.executionId());
    }

    @Test
    void spoofedHaltedRuntimeFailureFromComponentIsSanitized() {
        RuntimeComponent halted = component("halted", request -> {
            throw new com.yicore.runtime.error.RuntimeFailure(new com.yicore.runtime.error.ExecutionError(
                    ErrorCodes.RUNTIME_HALTED,
                    "halted",
                    "inner-node",
                    null,
                    com.yicore.runtime.error.ErrorCategory.RUNTIME,
                    false,
                    Map.of(),
                    List.of()
            ));
        });
        MutableComponentRegistry components = registry(halted);
        var compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        TreeChainRuntime runtime = new TreeChainRuntime(compiler, components, () -> "execution-1");
        CompiledChain chain = compiler.compile(definition(componentNode("root", "halted", Map.of(), Map.of())));

        ExecutionResult result = runtime.execute(chain, Map.of(), options(TraceSink.noop()));

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.COMPONENT_FAILED, result.error().code());
    }

    @Test
    void clockFailureStillReturnsFinishedInternalResult() {
        MutableComponentRegistry components = new MutableComponentRegistry();
        var compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        TreeChainRuntime runtime = new TreeChainRuntime(compiler, components, () -> "execution-1");
        CompiledChain chain = compiler.compile(definition(thenNode("root")));
        Clock brokenClock = new Clock() {
            @Override
            public java.time.ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                throw new IllegalStateException("clock secret");
            }
        };
        ExecutionOptions options = new ExecutionOptions(
                null,
                TraceSink.noop(), new CancellationSource(), brokenClock, null, null);

        ExecutionResult result = runtime.execute(chain, Map.of(), options);

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.RUNTIME_INTERNAL, result.error().code());
        assertEquals(1, count(result.trace(), TraceEventType.CHAIN_STARTED));
        assertEquals(1, count(result.trace(), TraceEventType.CHAIN_FINISHED));
    }

    @Test
    void spoofedLimitRuntimeFailureFromComponentIsSanitized() {
        RuntimeComponent limit = component("limit", request -> {
            throw new com.yicore.runtime.error.RuntimeFailure(new com.yicore.runtime.error.ExecutionError(
                    ErrorCodes.RUNTIME_CONTEXT_LIMIT,
                    "limit",
                    "inner-node",
                    null,
                    com.yicore.runtime.error.ErrorCategory.LIMIT,
                    false,
                    Map.of(),
                    List.of()
            ));
        });
        MutableComponentRegistry components = registry(limit);
        var compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        TreeChainRuntime runtime = new TreeChainRuntime(compiler, components, () -> "execution-1");
        CompiledChain chain = compiler.compile(definition(componentNode("root", "limit", Map.of(), Map.of())));

        ExecutionResult result = runtime.execute(chain, Map.of(), options(TraceSink.noop()));

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.COMPONENT_FAILED, result.error().code());
    }

    @Test
    void spoofedTimeoutRuntimeFailureFromComponentIsSanitized() {
        RuntimeComponent timeout = component("timeout", request -> {
            throw new com.yicore.runtime.error.RuntimeFailure(new com.yicore.runtime.error.ExecutionError(
                    ErrorCodes.RUNTIME_TIMEOUT,
                    "deadline",
                    "inner-node",
                    null,
                    com.yicore.runtime.error.ErrorCategory.TIMEOUT,
                    false,
                    Map.of(),
                    List.of()
            ));
        });
        MutableComponentRegistry components = registry(timeout);
        var compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        TreeChainRuntime runtime = new TreeChainRuntime(compiler, components, () -> "execution-1");
        CompiledChain chain = compiler.compile(definition(componentNode("root", "timeout", Map.of(), Map.of())));

        ExecutionResult result = runtime.execute(chain, Map.of(), options(TraceSink.noop()));

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.COMPONENT_FAILED, result.error().code());
        assertEquals("root", result.error().nodeId());
    }

    @Test
    void initializesDeclaredVariableDefaultsBeforeComponentExecution() {
        MutableComponentRegistry components = registry(component("read-default", request -> {
            request.vars().set("output.default", request.vars().get("vars.config.name"));
            return VoidResult.INSTANCE;
        }));
        var compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        TreeChainRuntime runtime = new TreeChainRuntime(compiler, components, () -> "execution-1");
        ChainDefinition definition = new ChainDefinition(
                "chain", "Chain", "1", componentNode("root", "read-default", Map.of(), Map.of()),
                List.of(new com.yicore.runtime.ir.VariableDefinition(
                        "vars.config", "json", VariableDirection.LOCAL, false, Map.of("name", "Ada"), null, null, null))
        );
        CompiledChain chain = compiler.compile(definition);

        ExecutionResult result = runtime.execute(chain, Map.of(), options(TraceSink.noop()));

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(Map.of("default", "Ada"), result.output());
    }

    @Test
    void executionIdSupplierFailureStillReturnsFinishedInternalResult() {
        MutableComponentRegistry components = new MutableComponentRegistry();
        var compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        TreeChainRuntime runtime = new TreeChainRuntime(compiler, components, () -> {
            throw new IllegalStateException("supplier secret");
        });
        CompiledChain chain = compiler.compile(definition(thenNode("root")));

        ExecutionResult result = runtime.execute(chain, Map.of(), options(TraceSink.noop()));

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.RUNTIME_INTERNAL, result.error().code());
        assertEquals(1, count(result.trace(), TraceEventType.CHAIN_STARTED));
        assertEquals(1, count(result.trace(), TraceEventType.CHAIN_FINISHED));
    }

    @Test
    void throwingExternalSinkStillReturnsConsistentLifecycle() {
        MutableComponentRegistry components = new MutableComponentRegistry();
        var compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        TreeChainRuntime runtime = new TreeChainRuntime(compiler, components, () -> "execution-1");
        CompiledChain chain = compiler.compile(definition(thenNode("root")));
        List<TraceEvent> accepted = new ArrayList<>();
        TraceSink throwing = event -> {
            accepted.add(event);
            throw new IllegalStateException("sink secret");
        };

        ExecutionResult result = runtime.execute(chain, Map.of(), options(throwing));

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertLifecycleMatchesResult(result, accepted);
    }

    @Test
    void externalSinkFailureDoesNotChangeExecutionOrInternalTrace() {
        MutableComponentRegistry components = new MutableComponentRegistry();
        var compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        TreeChainRuntime runtime = new TreeChainRuntime(compiler, components, () -> "execution-1");
        CompiledChain chain = compiler.compile(definition(thenNode("root")));
        AtomicInteger accepted = new AtomicInteger();
        TraceSink broken = event -> {
            if (accepted.incrementAndGet() == 2) {
                throw new IllegalStateException("external secret");
            }
        };

        ExecutionResult result = runtime.execute(chain, Map.of(), options(broken));

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(null, result.error());
        assertEquals(1, count(result.trace(), TraceEventType.CHAIN_STARTED));
        assertEquals(1, count(result.trace(), TraceEventType.CHAIN_FINISHED));
    }

    @Test
    void assignsSequenceBeforeForwardingEventsToExternalSink() {
        MutableComponentRegistry components = new MutableComponentRegistry();
        var compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        TreeChainRuntime runtime = new TreeChainRuntime(compiler, components, () -> "execution-1");
        CompiledChain chain = compiler.compile(definition(thenNode("root")));
        List<TraceEvent> external = new ArrayList<>();

        ExecutionResult result = runtime.execute(chain, Map.of(), options(external::add));

        assertEquals(List.of(1L, 2L, 3L, 4L), external.stream().map(TraceEvent::sequence).toList());
        assertEquals(result.trace(), external);
    }

    @Test
    void checksDepthBudgetBeforeStartingNestedNode() {
        AtomicInteger calls = new AtomicInteger();
        MutableComponentRegistry components = registry(component("noop", request -> {
            calls.incrementAndGet();
            return VoidResult.INSTANCE;
        }));
        var compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        TreeChainRuntime runtime = new TreeChainRuntime(compiler, components, () -> "execution-1");
        CompiledChain chain = compiler.compile(definition(thenNode("root",
                componentNode("nested", "noop", Map.of(), Map.of()))));
        ExecutionLimits defaults = ExecutionLimits.defaults();
        ExecutionLimits oneLevel = new ExecutionLimits(defaults.timeoutMs(), defaults.maxIterations(),
                defaults.maxParallelism(), 1, defaults.maxNodeExecutions(), defaults.maxContextBytes());
        ExecutionOptions options = new ExecutionOptions(
                null,
                TraceSink.noop(), new CancellationSource(), Clock.fixed(NOW, ZoneOffset.UTC), null, oneLevel);

        ExecutionResult result = runtime.execute(chain, Map.of(), options);

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.RUNTIME_DEPTH_LIMIT, result.error().code());
        assertEquals("nested", result.error().nodeId());
        assertEquals(0, calls.get());
        assertEquals(0, result.trace().stream()
                .filter(event -> event.type() == TraceEventType.NODE_STARTED)
                .filter(event -> "nested".equals(event.nodeId()))
                .count());
    }

    @Test
    void emitsOneChainStartAndFinishAroundSuccessfulEmptyThen() {
        MutableComponentRegistry components = new MutableComponentRegistry();
        var compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        TreeChainRuntime runtime = new TreeChainRuntime(compiler, components, () -> "execution-1");
        CompiledChain chain = compiler.compile(definition(thenNode("root")));
        InMemoryTraceSink external = new InMemoryTraceSink();

        ExecutionResult result = runtime.execute(chain, Map.of("name", "Ada"), options(external));

        assertEquals("execution-1", result.executionId());
        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(1, count(result.trace(), TraceEventType.CHAIN_STARTED));
        assertEquals(1, count(result.trace(), TraceEventType.CHAIN_FINISHED));
        assertEquals(List.of(
                TraceEventType.CHAIN_STARTED,
                TraceEventType.NODE_STARTED,
                TraceEventType.NODE_SUCCEEDED,
                TraceEventType.CHAIN_FINISHED
        ), result.trace().stream().map(TraceEvent::type).toList());
        assertEquals(result.trace().stream().map(TraceEvent::type).toList(),
                external.events().stream().map(TraceEvent::type).toList());
        assertEquals(List.of(1L, 2L, 3L, 4L), result.trace().stream().map(TraceEvent::sequence).toList());
        assertEquals(List.of(1L, 2L, 3L, 4L), external.events().stream().map(TraceEvent::sequence).toList());
        assertFalse(result.durationMs() < 0);
        assertThrows(UnsupportedOperationException.class, () -> result.output().put("x", true));
        assertThrows(UnsupportedOperationException.class, result.trace()::clear);
    }

    @Test
    void nestedFailureCompletesEachStartedAncestorExactlyOnce() {
        MutableComponentRegistry components = registry(component("fail", request -> {
            throw new IllegalStateException("boom");
        }));
        var compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        TreeChainRuntime runtime = new TreeChainRuntime(compiler, components, () -> "execution-1");
        CompiledChain chain = compiler.compile(definition(thenNode("root",
                componentNode("child", "fail", Map.of(), Map.of()))));

        ExecutionResult result = runtime.execute(chain, Map.of(), options(TraceSink.noop()));

        for (String nodeId : List.of("root", "child")) {
            assertEquals(1, result.trace().stream()
                    .filter(event -> nodeId.equals(event.nodeId()))
                    .filter(event -> event.type() == TraceEventType.NODE_STARTED)
                    .count());
            assertEquals(1, result.trace().stream()
                    .filter(event -> nodeId.equals(event.nodeId()))
                    .filter(event -> event.type() == TraceEventType.NODE_FAILED)
                    .count());
            assertEquals(0, result.trace().stream()
                    .filter(event -> nodeId.equals(event.nodeId()))
                    .filter(event -> event.type() == TraceEventType.NODE_SUCCEEDED)
                    .count());
        }
    }

    @Test
    void stopsThenAtFirstFailureAndFinishesChainExactlyOnce() {
        List<String> calls = new ArrayList<>();
        MutableComponentRegistry components = registry(
                component("first", request -> {
                    calls.add("first");
                    return VoidResult.INSTANCE;
                }),
                component("fail", request -> {
                    calls.add("fail");
                    throw new IllegalStateException("secret implementation detail");
                }),
                component("later", request -> {
                    calls.add("later");
                    return VoidResult.INSTANCE;
                })
        );
        var compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        TreeChainRuntime runtime = new TreeChainRuntime(compiler, components, () -> "execution-1");
        CompiledChain chain = compiler.compile(definition(thenNode("root",
                componentNode("first-node", "first", Map.of(), Map.of()),
                componentNode("fail-node", "fail", Map.of(), Map.of()),
                componentNode("later-node", "later", Map.of(), Map.of()))));

        ExecutionResult result = runtime.execute(chain, Map.of(), options(TraceSink.noop()));

        assertEquals(List.of("first", "fail"), calls);
        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.COMPONENT_FAILED, result.error().code());
        assertEquals("fail-node", result.error().nodeId());
        assertEquals("fail", result.error().componentCode());
        assertFalse(result.error().message().contains("secret"));
        assertFalse(result.error().message().contains("IllegalStateException"));
        assertEquals(1, count(result.trace(), TraceEventType.CHAIN_STARTED));
        assertEquals(1, count(result.trace(), TraceEventType.CHAIN_FINISHED));
        assertEquals(1, result.trace().stream()
                .filter(event -> event.type() == TraceEventType.NODE_FAILED)
                .filter(event -> "fail-node".equals(event.nodeId()))
                .count());
    }

    @Test
    void executesHaltNodeWithDefaultSuccessfulStatus() {
        MutableComponentRegistry components = new MutableComponentRegistry();
        var compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        TreeChainRuntime runtime = new TreeChainRuntime(compiler, components, () -> "execution-1");
        CompiledChain chain = compiler.compile(definition(node("unsupported", NodeType.HALT)));

        ExecutionResult result = runtime.execute(chain, Map.of(), options(TraceSink.noop()));

        assertEquals(ExecutionStatus.HALTED, result.status());
        assertEquals(null, result.error());
        assertEquals(1, count(result.trace(), TraceEventType.CHAIN_FINISHED));
    }

    @Test
    void commonWrapperChecksCancellationBeforeEachLaterNode() {
        AtomicInteger laterCalls = new AtomicInteger();
        CancellationSource cancellation = new CancellationSource();
        MutableComponentRegistry components = registry(
                component("cancel", request -> {
                    cancellation.cancel("stop after first");
                    return VoidResult.INSTANCE;
                }),
                component("later", request -> {
                    laterCalls.incrementAndGet();
                    return VoidResult.INSTANCE;
                })
        );
        var compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        TreeChainRuntime runtime = new TreeChainRuntime(compiler, components, () -> "execution-1");
        CompiledChain chain = compiler.compile(definition(thenNode("root",
                componentNode("cancel-node", "cancel", Map.of(), Map.of()),
                componentNode("later-node", "later", Map.of(), Map.of()))));
        ExecutionOptions options = new ExecutionOptions(
                null,
                TraceSink.noop(), cancellation, Clock.fixed(NOW, ZoneOffset.UTC), null, null);

        ExecutionResult result = runtime.execute(chain, Map.of(), options);

        assertEquals(ExecutionStatus.CANCELLED, result.status());
        assertEquals(0, laterCalls.get());
        assertEquals(0, result.trace().stream()
                .filter(event -> event.type() == TraceEventType.NODE_STARTED)
                .filter(event -> "later-node".equals(event.nodeId()))
                .count());
    }

    @Test
    void checksCancellationBeforeStartingRootNode() {
        AtomicInteger calls = new AtomicInteger();
        MutableComponentRegistry components = registry(component("noop", request -> {
            calls.incrementAndGet();
            return VoidResult.INSTANCE;
        }));
        var compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        TreeChainRuntime runtime = new TreeChainRuntime(compiler, components, () -> "execution-1");
        CompiledChain chain = compiler.compile(definition(componentNode("root", "noop", Map.of(), Map.of())));
        CancellationSource cancellation = new CancellationSource();
        cancellation.cancel("requested");
        ExecutionOptions options = new ExecutionOptions(
                null,
                TraceSink.noop(), cancellation, Clock.fixed(NOW, ZoneOffset.UTC), null, null);

        ExecutionResult result = runtime.execute(chain, Map.of(), options);

        assertEquals(ExecutionStatus.CANCELLED, result.status());
        assertEquals(ErrorCodes.RUNTIME_CANCELLED, result.error().code());
        assertEquals(0, calls.get());
        assertEquals(0, count(result.trace(), TraceEventType.NODE_STARTED));
        assertEquals(1, count(result.trace(), TraceEventType.CHAIN_FINISHED));
    }

    @Test
    void commonWrapperChecksDeadlineBeforeEachLaterNode() {
        AtomicInteger laterCalls = new AtomicInteger();
        MutableComponentRegistry components = registry(
                component("first", request -> VoidResult.INSTANCE),
                component("later", request -> {
                    laterCalls.incrementAndGet();
                    return VoidResult.INSTANCE;
                })
        );
        var compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        TreeChainRuntime runtime = new TreeChainRuntime(compiler, components, () -> "execution-1");
        CompiledChain compiled = compiler.compile(definition(thenNode("root",
                componentNode("first-node", "first", Map.of(), Map.of()),
                componentNode("later-node", "later", Map.of(), Map.of()))));
        CompiledChain chain = new CompiledChain(compiled.code(), compiled.name(), compiled.version(), compiled.root(),
                compiled.variables(), new ExecutionLimits(1, 10, 1, 10, 10, 1024), compiled.semanticHash());
        Clock advancing = new AdvancingClock(NOW, 7);
        ExecutionOptions options = new ExecutionOptions(
                null,
                TraceSink.noop(), new CancellationSource(), advancing, null, null);

        ExecutionResult result = runtime.execute(chain, Map.of(), options);

        assertEquals(ExecutionStatus.TIMED_OUT, result.status());
        assertEquals(0, laterCalls.get());
    }

    @Test
    void checksDeadlineBeforeStartingRootNode() {
        AtomicInteger calls = new AtomicInteger();
        MutableComponentRegistry components = registry(component("noop", request -> {
            calls.incrementAndGet();
            return VoidResult.INSTANCE;
        }));
        var compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        TreeChainRuntime runtime = new TreeChainRuntime(compiler, components, () -> "execution-1");
        CompiledChain compiled = compiler.compile(definition(componentNode("root", "noop", Map.of(), Map.of())));
        CompiledChain chain = new CompiledChain(compiled.code(), compiled.name(), compiled.version(), compiled.root(),
                compiled.variables(), new ExecutionLimits(1, 10, 1, 10, 10, 1024), compiled.semanticHash());
        Clock advancing = new AdvancingClock(NOW, 3);
        ExecutionOptions options = new ExecutionOptions(
                null,
                TraceSink.noop(), new CancellationSource(), advancing, null, null);

        ExecutionResult result = runtime.execute(chain, Map.of(), options);

        assertEquals(ExecutionStatus.TIMED_OUT, result.status());
        assertEquals(ErrorCodes.RUNTIME_TIMEOUT, result.error().code());
        assertEquals(0, calls.get());
        assertEquals(0, count(result.trace(), TraceEventType.NODE_STARTED));
    }

    @Test
    void initialTraceWriteConsumesExecutionBudget() {
        AtomicInteger calls = new AtomicInteger();
        MutableComponentRegistry components = registry(component("noop", request -> {
            calls.incrementAndGet();
            return VoidResult.INSTANCE;
        }));
        var compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        TreeChainRuntime runtime = new TreeChainRuntime(compiler, components, () -> "execution-1");
        CompiledChain chain = compiler.compile(definition(componentNode("root", "noop", Map.of(), Map.of())));
        MutableClock clock = new MutableClock();
        TraceSink slowStart = event -> {
            if (event.type() == TraceEventType.CHAIN_STARTED) {
                clock.advanceMillis(2);
            }
        };
        ExecutionLimits limits = new ExecutionLimits(1, 10, 1, 10, 10, 1024);

        ExecutionResult result = runtime.execute(chain, Map.of(), new ExecutionOptions(
                null,
                slowStart, new CancellationSource(), clock, null, limits));

        assertEquals(ExecutionStatus.TIMED_OUT, result.status());
        assertEquals(ErrorCodes.RUNTIME_TIMEOUT, result.error().code());
        assertEquals(0, calls.get());
        assertEquals(0, count(result.trace(), TraceEventType.NODE_STARTED));
    }

    @Test
    void finalNodeTraceWriteConsumesExecutionBudget() {
        MutableComponentRegistry components = new MutableComponentRegistry();
        var compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        TreeChainRuntime runtime = new TreeChainRuntime(compiler, components, () -> "execution-1");
        CompiledChain chain = compiler.compile(definition(thenNode("root")));
        MutableClock clock = new MutableClock();
        TraceSink slowFinish = event -> {
            if (event.type() == TraceEventType.NODE_SUCCEEDED) {
                clock.advanceMillis(2);
            }
        };
        ExecutionLimits limits = new ExecutionLimits(1, 10, 1, 10, 10, 1024);

        ExecutionResult result = runtime.execute(chain, Map.of(), new ExecutionOptions(
                null,
                slowFinish, new CancellationSource(), clock, null, limits));

        assertEquals(ExecutionStatus.TIMED_OUT, result.status());
        assertEquals(ErrorCodes.RUNTIME_TIMEOUT, result.error().code());
        assertEquals(1, count(result.trace(), TraceEventType.CHAIN_FINISHED));
    }

    @Test
    void invalidCompiledLimitsOverridePreventsInvalidChainLimitsFromRunning() {
        MutableComponentRegistry components = new MutableComponentRegistry();
        var compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        TreeChainRuntime runtime = new TreeChainRuntime(compiler, components, () -> "execution-1");
        CompiledChain valid = compiler.compile(definition(thenNode("root")));
        CompiledChain invalid = new CompiledChain(
                valid.code(), valid.name(), valid.version(), valid.root(), valid.variables(),
                new ExecutionLimits(-1, 1, 1, 1, 1, 1), valid.semanticHash());

        ExecutionResult result = runtime.execute(invalid, Map.of(), options(TraceSink.noop()));

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.RUNTIME_INTERNAL, result.error().code());
        assertEquals("Invalid execution limits", result.error().message());
    }

    @Test
    void validatesLimitsOverrideAgainstCanonicalHardMaximum() {
        MutableComponentRegistry components = new MutableComponentRegistry();
        var compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        TreeChainRuntime runtime = new TreeChainRuntime(compiler, components, () -> "execution-1");
        CompiledChain chain = compiler.compile(definition(thenNode("root")));
        ExecutionLimits hard = ExecutionLimits.hardMax();
        ExecutionLimits invalid = new ExecutionLimits(
                hard.timeoutMs() + 1, hard.maxIterations(), hard.maxParallelism(), hard.maxDepth(),
                hard.maxNodeExecutions(), hard.maxContextBytes());
        ExecutionOptions options = new ExecutionOptions(
                null,
                TraceSink.noop(), new CancellationSource(), Clock.fixed(NOW, ZoneOffset.UTC), null, invalid);

        ExecutionResult result = runtime.execute(chain, Map.of(), options);

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.RUNTIME_INTERNAL, result.error().code());
        assertEquals("Invalid execution limits", result.error().message());
        assertEquals(1, count(result.trace(), TraceEventType.CHAIN_STARTED));
        assertEquals(1, count(result.trace(), TraceEventType.CHAIN_FINISHED));
    }

    @Test
    void checksNodeBudgetBeforeLaterComponent() {
        List<String> calls = new ArrayList<>();
        MutableComponentRegistry components = registry(
                component("first", request -> {
                    calls.add("first");
                    return VoidResult.INSTANCE;
                }),
                component("later", request -> {
                    calls.add("later");
                    return VoidResult.INSTANCE;
                })
        );
        var compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        TreeChainRuntime runtime = new TreeChainRuntime(compiler, components, () -> "execution-1");
        CompiledChain chain = compiler.compile(definition(thenNode("root",
                componentNode("first-node", "first", Map.of(), Map.of()),
                componentNode("later-node", "later", Map.of(), Map.of()))));
        ExecutionLimits defaults = ExecutionLimits.defaults();
        ExecutionLimits twoNodes = new ExecutionLimits(defaults.timeoutMs(), defaults.maxIterations(),
                defaults.maxParallelism(), defaults.maxDepth(), 2, defaults.maxContextBytes());
        ExecutionOptions options = new ExecutionOptions(
                null,
                TraceSink.noop(), new CancellationSource(), Clock.fixed(NOW, ZoneOffset.UTC), null, twoNodes);

        ExecutionResult result = runtime.execute(chain, Map.of(), options);

        assertEquals(List.of("first"), calls);
        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.RUNTIME_NODE_LIMIT, result.error().code());
        assertEquals("later-node", result.error().nodeId());
        assertEquals(0, result.trace().stream()
                .filter(event -> event.type() == TraceEventType.NODE_STARTED)
                .filter(event -> "later-node".equals(event.nodeId()))
                .count());
    }

    @Test
    void recordsControlSignalAsNeutralNodeCompletionWithoutGenericFailure() {
        MutableComponentRegistry components = registry(component("halt", request -> {
            throw new HaltSignal(true, "stopped by test");
        }));
        var compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        TreeChainRuntime runtime = new TreeChainRuntime(compiler, components, () -> "execution-1");
        CompiledChain chain = compiler.compile(definition(componentNode("root", "halt", Map.of(), Map.of())));

        ExecutionResult result = runtime.execute(chain, Map.of(), options(TraceSink.noop()));

        assertEquals(ExecutionStatus.HALTED, result.status());
        assertEquals(null, result.error());
        assertEquals(0, count(result.trace(), TraceEventType.NODE_FAILED));
        TraceEvent completion = result.trace().stream()
                .filter(event -> event.type() == TraceEventType.NODE_SUCCEEDED)
                .findFirst()
                .orElseThrow();
        assertEquals("HALT", completion.details().get("control"));
    }

    @Test
    void invalidInputIsSanitizedAsInternalFailureAndStillFinishesChain() {
        MutableComponentRegistry components = new MutableComponentRegistry();
        var compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        TreeChainRuntime runtime = new TreeChainRuntime(compiler, components, () -> "execution-1");
        CompiledChain chain = compiler.compile(definition(thenNode("root")));

        ExecutionResult result = runtime.execute(chain, Map.of("unsafe", new Object()), options(TraceSink.noop()));

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.RUNTIME_INTERNAL, result.error().code());
        assertEquals("Runtime execution failed", result.error().message());
        assertFalse(result.error().message().contains("Object"));
        assertEquals(1, count(result.trace(), TraceEventType.CHAIN_FINISHED));
    }

    private static void assertLifecycleMatchesResult(ExecutionResult result, List<TraceEvent> external) {
        assertEquals(1, count(result.trace(), TraceEventType.CHAIN_STARTED));
        assertEquals(1, count(result.trace(), TraceEventType.CHAIN_FINISHED));
        TraceEvent finished = result.trace().getLast();
        assertEquals(TraceEventType.CHAIN_FINISHED, finished.type());
        assertEquals(result.status().name(), finished.details().get("status"));
        assertEquals(result.error(), finished.error());
        assertEquals(result.durationMs(), finished.durationMs());
        assertFalse(result.durationMs() < 0);
        if (external != null) {
            assertEquals(result.trace(), external);
        }
    }

    private static ExecutionOptions options(TraceSink sink) {
        return new ExecutionOptions(
                null,
                sink, new CancellationSource(), Clock.fixed(NOW, ZoneOffset.UTC), null, null);
    }

    private static long count(List<TraceEvent> events, TraceEventType type) {
        return events.stream().filter(event -> event.type() == type).count();
    }

    private static MutableComponentRegistry registry(RuntimeComponent... components) {
        MutableComponentRegistry registry = new MutableComponentRegistry();
        for (RuntimeComponent component : components) {
            registry.register(component);
        }
        return registry;
    }

    private static RuntimeComponent component(String code, ThrowingExecution execution) {
        ComponentContract contract = new ComponentContract(Set.of(), Set.of(), Map.of());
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
                return contract;
            }

            @Override
            public ComponentResult execute(ComponentRequest request) throws Exception {
                return execution.execute(request);
            }
        };
    }

    private static ChainDefinition definition(NodeDefinition root) {
        return new ChainDefinition("chain", "Chain", "1", root, List.of());
    }

    private static NodeDefinition thenNode(String id, NodeDefinition... children) {
        return new NodeDefinition(id, NodeType.THEN, null, List.of(children), null, null, null, null,
                Map.of(), null, null, null, List.of(), null, null, Map.of(), null, null, null, null,
                null, null, null, Map.of(), Map.of(), null, null, null, null, Map.of(), null);
    }

    private static NodeDefinition componentNode(
            String id,
            String component,
            Map<String, Object> config,
            Map<String, String> outputMap
    ) {
        return new NodeDefinition(id, NodeType.COMPONENT, null, List.of(), null, null, null, null,
                Map.of(), null, null, null, List.of(), null, component, config, null, null, null, null,
                null, null, null, Map.of(), outputMap, null, null, null, null, Map.of(), null);
    }

    private static NodeDefinition node(String id, NodeType type) {
        return new NodeDefinition(id, type, null, List.of(), null, null, null, null, Map.of(), null,
                null, null, List.of(), null, null, Map.of(), null, null, null, null, null, null, null, Map.of(), Map.of(), null, null, null, null, Map.of(), null);
    }

    @FunctionalInterface
    private interface ThrowingExecution {
        ComponentResult execute(ComponentRequest request) throws Exception;
    }

    private static final class AdvancingClock extends Clock {
        private final Instant base;
        private final AtomicInteger calls = new AtomicInteger();
        private final int expireAtCall;

        private AdvancingClock(Instant base, int expireAtCall) {
            this.base = base;
            this.expireAtCall = expireAtCall;
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return calls.incrementAndGet() >= expireAtCall ? base.plusMillis(1) : base;
        }
    }

    private static final class MutableClock extends Clock {
        private Instant current = NOW;

        void advanceMillis(long millis) {
            current = current.plusMillis(millis);
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }
    }
}
