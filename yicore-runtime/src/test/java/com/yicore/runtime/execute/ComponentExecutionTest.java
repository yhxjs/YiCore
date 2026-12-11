/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.budget.CancellationSource;
import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.compile.DefaultRuntimeCompiler;
import com.yicore.runtime.component.BooleanResult;
import com.yicore.runtime.component.ComponentContract;
import com.yicore.runtime.component.ComponentKind;
import com.yicore.runtime.component.ComponentRequest;
import com.yicore.runtime.component.ComponentResult;
import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.component.RuntimeComponent;
import com.yicore.runtime.component.SwitchResult;
import com.yicore.runtime.component.ValueResult;
import com.yicore.runtime.component.VoidResult;
import com.yicore.runtime.context.DefaultExecutionContext;
import com.yicore.runtime.context.MutableContext;
import com.yicore.runtime.context.ReadOnlyContext;
import com.yicore.runtime.error.ErrorCategory;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.error.ExecutionError;
import com.yicore.runtime.error.RuntimeFailure;
import com.yicore.runtime.ir.ChainDefinition;
import com.yicore.runtime.ir.ExecutionLimits;
import com.yicore.runtime.ir.NodeDefinition;
import com.yicore.runtime.ir.NodeType;
import com.yicore.runtime.trace.TraceSink;
import com.yicore.runtime.value.CanonicalJsonSize;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ComponentExecutionTest {
    private static final Instant NOW = Instant.parse("2026-07-28T10:00:00Z");

    @Test
    void mapsWholeNullValueWhenResultExplicitlyContainsNull() {
        MutableComponentRegistry components = registry(component("null-value", request -> new ValueResult(null)));
        TreeChainRuntime runtime = runtime(components, "execution-1");
        CompiledChain chain = runtime.compile(definition(componentNode(
                "root", "null-value", Map.of(), Map.of("value", "output.nullValue"))));

        ExecutionResult result = runtime.execute(chain, Map.of(), options());

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertTrue(result.output().containsKey("nullValue"));
        assertEquals(null, result.output().get("nullValue"));
    }

    @Test
    void writableComponentViewCannotPushScopesOrAccessExecutionContextApi() {
        MutableComponentRegistry components = registry(component("inspect", request -> {
            assertFalse(request.vars() instanceof com.yicore.runtime.context.ExecutionContext);
            return VoidResult.INSTANCE;
        }));
        TreeChainRuntime runtime = runtime(components, "execution-1");
        CompiledChain chain = runtime.compile(definition(
                componentNode("root", "inspect", Map.of(), Map.of())));

        ExecutionResult result = runtime.execute(chain, Map.of(), options());

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
    }

    @Test
    void componentRequestCarriesEffectiveOverriddenDeadline() {
        AtomicReference<ComponentRequest> captured = new AtomicReference<>();
        MutableComponentRegistry components = registry(component("inspect", request -> {
            captured.set(request);
            return VoidResult.INSTANCE;
        }));
        TreeChainRuntime runtime = runtime(components, "execution-1");
        CompiledChain chain = runtime.compile(definition(
                componentNode("root", "inspect", Map.of(), Map.of())));
        com.yicore.runtime.ir.ExecutionLimits defaults = com.yicore.runtime.ir.ExecutionLimits.defaults();
        com.yicore.runtime.ir.ExecutionLimits override = new com.yicore.runtime.ir.ExecutionLimits(
                5_000, defaults.maxIterations(), defaults.maxParallelism(), defaults.maxDepth(),
                defaults.maxNodeExecutions(), defaults.maxContextBytes());
        ExecutionOptions options = new ExecutionOptions(
                null,
                TraceSink.noop(), new CancellationSource(), Clock.fixed(NOW, ZoneOffset.UTC), null, override);

        ExecutionResult result = runtime.execute(chain, Map.of(), options);

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(NOW.plusMillis(5_000), captured.get().deadline().instant());
    }

    @Test
    void buildsRequestWithReadOnlyInputMutableGuardedVarsAndPlainMetadata() {
        AtomicReference<ComponentRequest> captured = new AtomicReference<>();
        MutableComponentRegistry components = registry(component("inspect", request -> {
            captured.set(request);
            assertEquals("Ada", request.input().get("input.name"));
            assertEquals("execution-7", request.input().get("meta.executionId"));
            assertEquals("chain", request.input().get("meta.chainCode"));
            assertEquals("1", request.input().get("meta.chainVersion"));
            assertEquals(NOW.toString(), request.input().get("meta.startedAt"));
            assertFalse(request.input() instanceof MutableContext);
            request.vars().set("vars.seen", true);
            request.vars().set("output.accepted", request.input().get("input.name"));
            return VoidResult.INSTANCE;
        }));
        TreeChainRuntime runtime = runtime(components, "execution-7");
        CompiledChain chain = runtime.compile(definition(componentNode(
                "inspect-node", "inspect", Map.of("mode", "strict"), Map.of())));

        ExecutionResult result = runtime.execute(chain, Map.of("name", "Ada"), options());

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(Map.of("accepted", "Ada"), result.output());
        ComponentRequest request = captured.get();
        assertEquals("inspect-node", request.nodeId());
        assertEquals("execution-7", request.executionId());
        assertEquals(1, request.attempt());
        assertEquals(Map.of("mode", "strict"), request.config());
        assertThrows(UnsupportedOperationException.class, () -> request.config().put("late", true));
        assertNotSame(request.input(), request.vars());
    }

    @Test
    void executesComponentsInThenOrderAndSharesContextWrites() {
        List<String> calls = new ArrayList<>();
        MutableComponentRegistry components = registry(
                component("first", request -> {
                    calls.add("first");
                    return new ValueResult(Map.of("id", 7));
                }),
                component("second", request -> {
                    calls.add("second:" + request.vars().get("vars.firstId"));
                    return new ValueResult(request.vars().get("vars.firstId"));
                })
        );
        TreeChainRuntime runtime = runtime(components, "execution-1");
        CompiledChain chain = runtime.compile(definition(thenNode("root",
                componentNode("first-node", "first", Map.of(), Map.of("id", "vars.firstId")),
                componentNode("second-node", "second", Map.of(), Map.of("value", "output.finalId")))));

        ExecutionResult result = runtime.execute(chain, Map.of(), options());

        assertEquals(List.of("first", "second:7"), calls);
        assertEquals(Map.of("finalId", 7), result.output());
    }

    @Test
    void mapsEachNonVoidResultTypeOnlyWhenTargetIsConfigured() {
        MutableComponentRegistry components = registry(
                component("value", request -> new ValueResult(Map.of("name", "Ada"))),
                component("boolean", request -> new BooleanResult(true)),
                component("switch", request -> new SwitchResult("premium")),
                component("void", request -> VoidResult.INSTANCE)
        );
        TreeChainRuntime runtime = runtime(components, "execution-1");
        CompiledChain chain = runtime.compile(definition(thenNode("root",
                componentNode("value-node", "value", Map.of(), Map.of("name", "output.name")),
                componentNode("boolean-node", "boolean", Map.of(), Map.of("value", "vars.allowed")),
                componentNode("switch-node", "switch", Map.of("targetPath", "output.tier"), Map.of()),
                componentNode("void-node", "void", Map.of("targetPath", "output.void"),
                        Map.of("value", "output.voidMapped")))));

        ExecutionResult result = runtime.execute(chain, Map.of(), options());

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(Map.of("name", "Ada", "tier", "premium"), result.output());
    }

    @Test
    void keepsValueBooleanAndSwitchResultsNodeLocalWhenNoTargetExists() {
        MutableComponentRegistry components = registry(
                component("value", request -> new ValueResult(List.of("a", "b"))),
                component("boolean", request -> new BooleanResult(false)),
                component("switch", request -> new SwitchResult("basic"))
        );
        TreeChainRuntime runtime = runtime(components, "execution-1");
        CompiledChain chain = runtime.compile(definition(thenNode("root",
                componentNode("value-node", "value", Map.of(), Map.of()),
                componentNode("boolean-node", "boolean", Map.of(), Map.of()),
                componentNode("switch-node", "switch", Map.of(), Map.of()))));

        ExecutionResult result = runtime.execute(chain, Map.of(), options());

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(Map.of(), result.output());
    }

    @Test
    void componentCannotWriteInputOrMetadataThroughMutableView() {
        AtomicInteger laterCalls = new AtomicInteger();
        MutableComponentRegistry components = registry(
                component("violate", request -> {
                    request.vars().set("input.name", "changed");
                    return VoidResult.INSTANCE;
                }),
                component("later", request -> {
                    laterCalls.incrementAndGet();
                    return VoidResult.INSTANCE;
                })
        );
        TreeChainRuntime runtime = runtime(components, "execution-1");
        CompiledChain chain = runtime.compile(definition(thenNode("root",
                componentNode("violate-node", "violate", Map.of(), Map.of()),
                componentNode("later-node", "later", Map.of(), Map.of()))));

        ExecutionResult result = runtime.execute(chain, Map.of("name", "Ada"), options());

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.COMPONENT_FAILED, result.error().code());
        assertEquals("violate-node", result.error().nodeId());
        assertEquals("violate", result.error().componentCode());
        assertFalse(result.error().message().contains("read-only"));
        assertEquals(0, laterCalls.get());
    }

    @Test
    void sanitizesUnexpectedComponentExceptionAndInvokesComponentOnce() {
        AtomicInteger attempts = new AtomicInteger();
        MutableComponentRegistry components = registry(component("explode", request -> {
            attempts.incrementAndGet();
            throw new IllegalStateException("password=secret java.lang.IllegalStateException");
        }));
        TreeChainRuntime runtime = runtime(components, "execution-1");
        CompiledChain chain = runtime.compile(definition(componentNode("root", "explode", Map.of(), Map.of())));

        ExecutionResult result = runtime.execute(chain, Map.of(), options());

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.COMPONENT_FAILED, result.error().code());
        assertEquals("Component execution failed", result.error().message());
        assertFalse(result.error().message().contains("secret"));
        assertFalse(result.error().message().contains("java.lang"));
        assertFalse(result.error().details().values().stream().anyMatch(value -> value instanceof Throwable));
        assertEquals(1, attempts.get());
    }

    @Test
    void treatsNullComponentResultAsStableComponentFailure() {
        MutableComponentRegistry components = registry(component("null-result", request -> null));
        TreeChainRuntime runtime = runtime(components, "execution-1");
        CompiledChain chain = runtime.compile(definition(
                componentNode("root", "null-result", Map.of(), Map.of())));

        ExecutionResult result = runtime.execute(chain, Map.of(), options());

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.COMPONENT_FAILED, result.error().code());
        assertEquals("null-result", result.error().componentCode());
    }

    @Test
    void canonicalContextLimitIsInclusiveAndLimitPlusOneFails() {
        Map<String, Object> input = Map.of("payload", "x".repeat(200));
        long exactBytes = canonicalInitialStateBytes(input);
        MutableComponentRegistry atLimitComponents = registry(component("noop", request -> VoidResult.INSTANCE));
        TreeChainRuntime atLimitRuntime = runtime(atLimitComponents, "execution-1");
        CompiledChain atLimitChain = atLimitRuntime.compile(definition(
                componentNode("root", "noop", Map.of(), Map.of())));

        ExecutionResult atLimit = atLimitRuntime.execute(
                atLimitChain, input, optionsWithContextLimit(exactBytes));

        assertEquals(ExecutionStatus.SUCCEEDED, atLimit.status());

        AtomicInteger calls = new AtomicInteger();
        MutableComponentRegistry belowLimitComponents = registry(component("noop", request -> {
            calls.incrementAndGet();
            return VoidResult.INSTANCE;
        }));
        TreeChainRuntime belowLimitRuntime = runtime(belowLimitComponents, "execution-1");
        CompiledChain belowLimitChain = belowLimitRuntime.compile(definition(
                componentNode("root", "noop", Map.of(), Map.of())));

        ExecutionResult belowLimit = belowLimitRuntime.execute(
                belowLimitChain, input, optionsWithContextLimit(exactBytes - 1));

        assertEquals(ExecutionStatus.FAILED, belowLimit.status());
        assertEquals(ErrorCodes.RUNTIME_CONTEXT_LIMIT, belowLimit.error().code());
        assertEquals(0, calls.get());
    }

    @Test
    void rollsBackAllDirectWritesWhenComponentFailsAfterWriting() {
        MutableComponentRegistry components = registry(component("write-then-fail", request -> {
            request.vars().set("vars.transient", "discard");
            request.vars().set("output.transient", "discard");
            throw new AssertionError("secret assertion");
        }));
        TreeChainRuntime runtime = runtime(components, "execution-1");
        CompiledChain chain = runtime.compile(definition(
                componentNode("root", "write-then-fail", Map.of(), Map.of())));

        ExecutionResult result = runtime.execute(chain, Map.of(), options());

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.COMPONENT_FAILED, result.error().code());
        assertEquals(Map.of(), result.output());
        assertEquals("Component execution failed", result.error().message());
    }

    @Test
    void rejectsCyclicDirectComponentWriteAsControlledComponentFailure() {
        MutableComponentRegistry components = registry(component("cyclic", request -> {
            List<Object> cycle = new ArrayList<>();
            cycle.add(cycle);
            request.vars().set("output.cycle", cycle);
            return VoidResult.INSTANCE;
        }));
        TreeChainRuntime runtime = runtime(components, "execution-1");
        CompiledChain chain = runtime.compile(definition(
                componentNode("root", "cyclic", Map.of(), Map.of())));

        ExecutionResult result = runtime.execute(chain, Map.of(), options());

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.COMPONENT_FAILED, result.error().code());
        assertEquals("root", result.error().nodeId());
        assertEquals(Map.of(), result.output());
    }

    @Test
    void rejectsContextLimitForDirectWritesWithoutCommittingAnyWrite() {
        MutableComponentRegistry components = registry(component("large", request -> {
            request.vars().set("vars.partial", "discard");
            request.vars().set("output.large", "x".repeat(2_000));
            return VoidResult.INSTANCE;
        }));
        TreeChainRuntime runtime = runtime(components, "execution-1");
        CompiledChain chain = runtime.compile(definition(
                componentNode("root", "large", Map.of(), Map.of())));

        ExecutionResult result = runtime.execute(chain, Map.of(), optionsWithContextLimit(300));

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.RUNTIME_CONTEXT_LIMIT, result.error().code());
        assertEquals("root", result.error().nodeId());
        assertEquals(Map.of(), result.output());
    }

    @Test
    void rejectsContextLimitForOutputMappingAndNestedTargetWithoutPartialCommit() {
        MutableComponentRegistry components = registry(component("large", request ->
                new ValueResult(Map.of("mapped", "m".repeat(1_000), "target", "t".repeat(1_000)))));
        TreeChainRuntime runtime = runtime(components, "execution-1");
        java.util.LinkedHashMap<String, String> mappings = new java.util.LinkedHashMap<>();
        mappings.put("mapped", "output.partial");
        CompiledChain chain = runtime.compile(definition(componentNode(
                "root", "large", Map.of("targetPath", "output.nested.value"), mappings)));

        ExecutionResult result = runtime.execute(chain, Map.of(), optionsWithContextLimit(500));

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.RUNTIME_CONTEXT_LIMIT, result.error().code());
        assertEquals(Map.of(), result.output());
    }

    @Test
    void failedLaterComponentBoundaryPreservesOnlyPriorSuccessfulCommit() {
        MutableComponentRegistry components = registry(
                component("first", request -> {
                    request.vars().set("output.kept", "yes");
                    return VoidResult.INSTANCE;
                }),
                component("second", request -> {
                    request.vars().set("output.discarded", "x".repeat(2_000));
                    return VoidResult.INSTANCE;
                })
        );
        TreeChainRuntime runtime = runtime(components, "execution-1");
        CompiledChain chain = runtime.compile(definition(thenNode("root",
                componentNode("first-node", "first", Map.of(), Map.of()),
                componentNode("second-node", "second", Map.of(), Map.of()))));

        ExecutionResult result = runtime.execute(chain, Map.of(), optionsWithContextLimit(500));

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.RUNTIME_CONTEXT_LIMIT, result.error().code());
        assertEquals(Map.of("kept", "yes"), result.output());
    }

    @Test
    void spoofedRuntimeFailuresFromComponentAreAlwaysSanitized() {
        List<ExecutionError> spoofed = List.of(
                new ExecutionError(ErrorCodes.RUNTIME_INTERNAL, "secret internal", "spoofed", "fake",
                        ErrorCategory.INTERNAL, true, Map.of("secret", "value"), List.of()),
                new ExecutionError(ErrorCodes.RUNTIME_CANCELLED, "secret cancelled", "spoofed", null,
                        ErrorCategory.CANCELLED, true, Map.of("secret", "value"), List.of()),
                new ExecutionError(ErrorCodes.RUNTIME_TIMEOUT, "secret timeout", "spoofed", null,
                        ErrorCategory.TIMEOUT, true, Map.of("secret", "value"), List.of()),
                new ExecutionError(ErrorCodes.RUNTIME_CONTEXT_LIMIT, "secret limit", "spoofed", null,
                        ErrorCategory.LIMIT, true, Map.of("secret", "value"), List.of())
        );

        for (ExecutionError spoof : spoofed) {
            MutableComponentRegistry components = registry(component("spoof", request -> {
                throw new RuntimeFailure(spoof);
            }));
            TreeChainRuntime runtime = runtime(components, "execution-1");
            CompiledChain chain = runtime.compile(definition(
                    componentNode("current-node", "spoof", Map.of(), Map.of())));

            ExecutionResult result = runtime.execute(chain, Map.of(), options());

            assertEquals(ExecutionStatus.FAILED, result.status());
            assertEquals(ErrorCodes.COMPONENT_FAILED, result.error().code());
            assertEquals("Component execution failed", result.error().message());
            assertEquals("current-node", result.error().nodeId());
            assertEquals("spoof", result.error().componentCode());
            assertEquals(ErrorCategory.COMPONENT, result.error().category());
            assertFalse(result.error().retryable());
            assertEquals(Map.of(), result.error().details());
        }
    }

    @Test
    void trustedActionFailureIsRebuiltWithCanonicalCurrentNodeFields() {
        ExecutionError suppressed = new ExecutionError(
                ErrorCodes.RUNTIME_INTERNAL,
                "suppressed secret",
                "suppressed-node",
                "suppressed-component",
                ErrorCategory.INTERNAL,
                true,
                Map.of("suppressedSecret", "value"),
                List.of()
        );
        MutableComponentRegistry components = registry(component("action", request -> {
            throw new RuntimeFailure(new ExecutionError(
                    ErrorCodes.COMPONENT_ACTION_FAILED,
                    "caller controlled secret",
                    "spoofed-node",
                    "spoofed-component",
                    ErrorCategory.COMPONENT,
                    false,
                    Map.of("secret", "value"),
                    List.of(suppressed)
            ));
        }));
        TreeChainRuntime runtime = runtime(components, "execution-1");
        CompiledChain chain = runtime.compile(definition(
                componentNode("current-node", "action", Map.of(), Map.of())));

        ExecutionResult result = runtime.execute(chain, Map.of(), options());

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.COMPONENT_ACTION_FAILED, result.error().code());
        assertEquals("Action execution failed", result.error().message());
        assertEquals("current-node", result.error().nodeId());
        assertEquals("action", result.error().componentCode());
        assertEquals(ErrorCategory.COMPONENT, result.error().category());
        assertFalse(result.error().retryable());
        assertEquals(Map.of(), result.error().details());
        assertEquals(List.of(), result.error().suppressedErrors());
    }

    @Test
    void invalidActionFailuresDowngradeToCanonicalComponentFailure() {
        List<ExecutionError> invalidFailures = List.of(
                new ExecutionError(
                        ErrorCodes.COMPONENT_ACTION_FAILED,
                        "wrong category secret",
                        "spoofed-node",
                        "spoofed-component",
                        ErrorCategory.RUNTIME,
                        false,
                        Map.of("secret", "value"),
                        List.of()
                ),
                new ExecutionError(
                        ErrorCodes.COMPONENT_ACTION_FAILED,
                        "retryable secret",
                        "spoofed-node",
                        "spoofed-component",
                        ErrorCategory.COMPONENT,
                        true,
                        Map.of("secret", "value"),
                        List.of()
                )
        );

        for (ExecutionError invalidFailure : invalidFailures) {
            MutableComponentRegistry components = registry(component("action", request -> {
                throw new RuntimeFailure(invalidFailure);
            }));
            TreeChainRuntime runtime = runtime(components, "execution-1");
            CompiledChain chain = runtime.compile(definition(
                    componentNode("current-node", "action", Map.of(), Map.of())));

            ExecutionResult result = runtime.execute(chain, Map.of(), options());

            assertEquals(ExecutionStatus.FAILED, result.status());
            assertEquals(ErrorCodes.COMPONENT_FAILED, result.error().code());
            assertEquals("Component execution failed", result.error().message());
            assertEquals("current-node", result.error().nodeId());
            assertEquals("action", result.error().componentCode());
            assertEquals(ErrorCategory.COMPONENT, result.error().category());
            assertFalse(result.error().retryable());
            assertEquals(Map.of(), result.error().details());
            assertEquals(List.of(), result.error().suppressedErrors());
        }
    }

    @Test
    void tryCanCatchOnlyTheExactTrustedActionFailureCode() {
        AtomicInteger catchCalls = new AtomicInteger();
        MutableComponentRegistry components = registry(
                component("action", request -> {
                    throw new RuntimeFailure(new ExecutionError(
                            ErrorCodes.COMPONENT_ACTION_FAILED,
                            "action failed",
                            null,
                            null,
                            ErrorCategory.COMPONENT,
                            false,
                            Map.of(),
                            List.of()
                    ));
                }),
                component("catcher", request -> {
                    catchCalls.incrementAndGet();
                    return VoidResult.INSTANCE;
                })
        );
        TreeChainRuntime runtime = runtime(components, "execution-1");
        CompiledChain chain = runtime.compile(definition(tryNode(
                "try",
                componentNode("action-node", "action", Map.of(), Map.of()),
                componentNode("catch-node", "catcher", Map.of(), Map.of()),
                List.of(ErrorCodes.COMPONENT_ACTION_FAILED)
        )));

        ExecutionResult result = runtime.execute(chain, Map.of(), options());

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(1, catchCalls.get());
    }

    @Test
    void tryActionCatchDoesNotCatchOtherComponentFailureCodes() {
        List<ExecutionError> failures = List.of(
                new ExecutionError(ErrorCodes.COMPONENT_FAILED, "failed", null, null,
                        ErrorCategory.COMPONENT, false, Map.of(), List.of()),
                new ExecutionError(ErrorCodes.COMPONENT_NOT_FOUND, "missing", null, null,
                        ErrorCategory.COMPONENT, false, Map.of(), List.of()),
                new ExecutionError(ErrorCodes.RUNTIME_TIMEOUT, "timeout", null, null,
                        ErrorCategory.TIMEOUT, false, Map.of(), List.of()),
                new ExecutionError(ErrorCodes.RUNTIME_CANCELLED, "cancelled", null, null,
                        ErrorCategory.CANCELLED, false, Map.of(), List.of())
        );

        for (ExecutionError failure : failures) {
            AtomicInteger catchCalls = new AtomicInteger();
            MutableComponentRegistry components = registry(
                    component("fail", request -> {
                        throw new RuntimeFailure(failure);
                    }),
                    component("catcher", request -> {
                        catchCalls.incrementAndGet();
                        return VoidResult.INSTANCE;
                    })
            );
            TreeChainRuntime runtime = runtime(components, "execution-1");
            CompiledChain chain = runtime.compile(definition(tryNode(
                    "try",
                    componentNode("failure-node", "fail", Map.of(), Map.of()),
                    componentNode("catch-node", "catcher", Map.of(), Map.of()),
                    List.of(ErrorCodes.COMPONENT_ACTION_FAILED)
            )));

            ExecutionResult result = runtime.execute(chain, Map.of(), options());

            assertEquals(ExecutionStatus.FAILED, result.status());
            assertEquals(ErrorCodes.COMPONENT_FAILED, result.error().code());
            assertEquals(0, catchCalls.get());
        }
    }

    @Test
    void tryActionCatchDoesNotCatchVerifiedCancellation() {
        AtomicInteger catchCalls = new AtomicInteger();
        CancellationSource cancellation = new CancellationSource();
        MutableComponentRegistry components = registry(
                component("cancel", request -> {
                    cancellation.cancel("cancelled");
                    request.cancellation().throwIfCancelled(request.nodeId());
                    return VoidResult.INSTANCE;
                }),
                component("catcher", request -> {
                    catchCalls.incrementAndGet();
                    return VoidResult.INSTANCE;
                })
        );
        TreeChainRuntime runtime = runtime(components, "execution-1");
        CompiledChain chain = runtime.compile(definition(tryNode(
                "try",
                componentNode("cancel-node", "cancel", Map.of(), Map.of()),
                componentNode("catch-node", "catcher", Map.of(), Map.of()),
                List.of(ErrorCodes.COMPONENT_ACTION_FAILED)
        )));
        ExecutionOptions options = new ExecutionOptions(
                null,
                TraceSink.noop(), cancellation, Clock.fixed(NOW, ZoneOffset.UTC), null, null);

        ExecutionResult result = runtime.execute(chain, Map.of(), options);

        assertEquals(ExecutionStatus.CANCELLED, result.status());
        assertEquals(ErrorCodes.RUNTIME_CANCELLED, result.error().code());
        assertEquals(0, catchCalls.get());
    }

    @Test
    void tryActionCatchDoesNotCatchVerifiedTimeout() {
        AtomicInteger catchCalls = new AtomicInteger();
        MutableComponentRegistry components = registry(
                component("timeout", request -> {
                    request.deadline().throwIfExpired(request.nodeId());
                    return VoidResult.INSTANCE;
                }),
                component("catcher", request -> {
                    catchCalls.incrementAndGet();
                    return VoidResult.INSTANCE;
                })
        );
        TreeChainRuntime runtime = runtime(components, "execution-1");
        CompiledChain compiled = runtime.compile(definition(tryNode(
                "try",
                componentNode("timeout-node", "timeout", Map.of(), Map.of()),
                componentNode("catch-node", "catcher", Map.of(), Map.of()),
                List.of(ErrorCodes.COMPONENT_ACTION_FAILED)
        )));
        ExecutionLimits defaults = ExecutionLimits.defaults();
        CompiledChain chain = new CompiledChain(
                compiled.code(), compiled.name(), compiled.version(), compiled.root(), compiled.variables(),
                new ExecutionLimits(1, defaults.maxIterations(), defaults.maxParallelism(), defaults.maxDepth(),
                        defaults.maxNodeExecutions(), defaults.maxContextBytes()),
                compiled.semanticHash());
        Clock clock = new ComponentExpiryClock(NOW, 7);
        ExecutionOptions options = new ExecutionOptions(
                null,
                TraceSink.noop(), new CancellationSource(), clock, null, null);

        ExecutionResult result = runtime.execute(chain, Map.of(), options);

        assertEquals(ExecutionStatus.TIMED_OUT, result.status());
        assertEquals(ErrorCodes.RUNTIME_TIMEOUT, result.error().code());
        assertEquals(0, catchCalls.get());
    }

    @Test
    void verifiedCancellationRebuildsCanonicalCurrentNodeFailure() {
        CancellationSource cancellation = new CancellationSource();
        MutableComponentRegistry components = registry(component("cancel", request -> {
            cancellation.cancel("approved reason");
            throw new RuntimeFailure(new ExecutionError(
                    ErrorCodes.RUNTIME_CANCELLED,
                    "secret spoofed message",
                    "spoofed-node",
                    "spoofed-component",
                    ErrorCategory.CANCELLED,
                    true,
                    Map.of("secret", "value"),
                    List.of()
            ));
        }));
        TreeChainRuntime runtime = runtime(components, "execution-1");
        CompiledChain chain = runtime.compile(definition(
                componentNode("current-node", "cancel", Map.of(), Map.of())));
        ExecutionOptions options = new ExecutionOptions(
                null,
                TraceSink.noop(), cancellation, Clock.fixed(NOW, ZoneOffset.UTC), null, null);

        ExecutionResult result = runtime.execute(chain, Map.of(), options);

        assertEquals(ExecutionStatus.CANCELLED, result.status());
        assertEquals(ErrorCodes.RUNTIME_CANCELLED, result.error().code());
        assertEquals("approved reason", result.error().message());
        assertEquals("current-node", result.error().nodeId());
        assertEquals(null, result.error().componentCode());
        assertEquals(Map.of(), result.error().details());
        assertFalse(result.error().retryable());
    }

    @Test
    void preservesCancellationFailureOnlyWhenSuppliedTokenIsCurrentlyCancelled() {
        CancellationSource cancellation = new CancellationSource();
        MutableComponentRegistry components = registry(component("cancel", request -> {
            cancellation.cancel("cancelled");
            request.cancellation().throwIfCancelled(request.nodeId());
            return VoidResult.INSTANCE;
        }));
        TreeChainRuntime runtime = runtime(components, "execution-1");
        CompiledChain chain = runtime.compile(definition(
                componentNode("root", "cancel", Map.of(), Map.of())));
        ExecutionOptions options = new ExecutionOptions(
                null,
                TraceSink.noop(), cancellation, Clock.fixed(NOW, ZoneOffset.UTC), null, null);

        ExecutionResult result = runtime.execute(chain, Map.of(), options);

        assertEquals(ExecutionStatus.CANCELLED, result.status());
        assertEquals(ErrorCodes.RUNTIME_CANCELLED, result.error().code());
        assertEquals("root", result.error().nodeId());
    }

    @Test
    void preservesTimeoutFailureOnlyWhenSuppliedDeadlineIsCurrentlyExpired() {
        MutableComponentRegistry components = registry(component("timeout", request -> {
            request.deadline().throwIfExpired(request.nodeId());
            return VoidResult.INSTANCE;
        }));
        TreeChainRuntime runtime = runtime(components, "execution-1");
        CompiledChain compiled = runtime.compile(definition(
                componentNode("root", "timeout", Map.of(), Map.of())));
        ExecutionLimits defaults = ExecutionLimits.defaults();
        CompiledChain chain = new CompiledChain(
                compiled.code(), compiled.name(), compiled.version(), compiled.root(), compiled.variables(),
                new ExecutionLimits(1, defaults.maxIterations(), defaults.maxParallelism(), defaults.maxDepth(),
                        defaults.maxNodeExecutions(), defaults.maxContextBytes()),
                compiled.semanticHash());
        Clock clock = new ComponentExpiryClock(NOW);
        ExecutionOptions options = new ExecutionOptions(
                null,
                TraceSink.noop(), new CancellationSource(), clock, null, null);

        ExecutionResult result = runtime.execute(chain, Map.of(), options);

        assertEquals(ExecutionStatus.TIMED_OUT, result.status());
        assertEquals(ErrorCodes.RUNTIME_TIMEOUT, result.error().code());
        assertEquals("root", result.error().nodeId());
    }

    @Test
    void nonStringConfigTargetFailsStablyWithoutWritingOutput() {
        MutableComponentRegistry components = registry(component(
                "value", request -> new ValueResult("value")));
        TreeChainRuntime runtime = runtime(components, "execution-1");
        CompiledChain chain = runtime.compile(definition(componentNode(
                "root", "value", Map.of("targetPath", 7), Map.of())));

        ExecutionResult result = runtime.execute(chain, Map.of(), options());

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.COMPONENT_FAILED, result.error().code());
        assertEquals(Map.of(), result.output());
    }

    @Test
    void duplicateConfiguredTargetsFailInsteadOfSilentlyOverwriting() {
        MutableComponentRegistry components = registry(component(
                "value", request -> new ValueResult(Map.of("first", 1, "second", 2))));
        TreeChainRuntime runtime = runtime(components, "execution-1");
        java.util.LinkedHashMap<String, String> mappings = new java.util.LinkedHashMap<>();
        mappings.put("first", "output.value");
        mappings.put("second", "output.value");
        CompiledChain chain = runtime.compile(definition(componentNode(
                "root", "value", Map.of(), mappings)));

        ExecutionResult result = runtime.execute(chain, Map.of(), options());

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(Map.of(), result.output());
    }

    @Test
    void outputMappingsAreTransactionalWhenTargetPathsOverlap() {
        MutableComponentRegistry components = registry(component(
                "value", request -> new ValueResult(Map.of("parent", Map.of("child", 1), "child", 2))));
        TreeChainRuntime runtime = runtime(components, "execution-1");
        java.util.LinkedHashMap<String, String> mappings = new java.util.LinkedHashMap<>();
        mappings.put("parent", "output.value");
        mappings.put("child", "output.value.child");
        CompiledChain chain = runtime.compile(definition(componentNode(
                "root", "value", Map.of(), mappings)));

        ExecutionResult result = runtime.execute(chain, Map.of(), options());

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(Map.of(), result.output());
    }

    @Test
    void outputMapCanSelectPlainJsonListElements() {
        MutableComponentRegistry components = registry(component(
                "value", request -> new ValueResult(Map.of("items", List.of(Map.of("id", 7))))));
        TreeChainRuntime runtime = runtime(components, "execution-1");
        CompiledChain chain = runtime.compile(definition(componentNode(
                "root", "value", Map.of(), Map.of("items.0.id", "output.id"))));

        ExecutionResult result = runtime.execute(chain, Map.of(), options());

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(Map.of("id", 7), result.output());
    }

    @Test
    void outputMappingsAreTransactionalWhenATargetWriteIsInvalid() {
        MutableComponentRegistry components = registry(component(
                "value", request -> new ValueResult(Map.of("first", 1, "second", 2))));
        TreeChainRuntime runtime = runtime(components, "execution-1");
        java.util.LinkedHashMap<String, String> mappings = new java.util.LinkedHashMap<>();
        mappings.put("first", "output.present");
        mappings.put("second", "input.illegal");
        CompiledChain chain = runtime.compile(definition(componentNode(
                "root", "value", Map.of(), mappings)));

        ExecutionResult result = runtime.execute(chain, Map.of(), options());

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(Map.of(), result.output());
    }

    @Test
    void outputMappingsAreTransactionalWhenAFullMappingCannotBeApplied() {
        MutableComponentRegistry components = registry(component(
                "value", request -> new ValueResult(Map.of("present", 1))));
        TreeChainRuntime runtime = runtime(components, "execution-1");
        java.util.LinkedHashMap<String, String> mappings = new java.util.LinkedHashMap<>();
        mappings.put("present", "output.present");
        mappings.put("missing", "output.missing");
        CompiledChain chain = runtime.compile(definition(componentNode(
                "root",
                "value",
                Map.of(),
                mappings
        )));

        ExecutionResult result = runtime.execute(chain, Map.of(), options());

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(Map.of(), result.output());
    }

    @Test
    void componentContextAndNodeResultCommitAsOneSuccessUnit() {
        MutableComponentRegistry components = registry(component("value", request -> {
            request.vars().set("vars.direct", "kept");
            return new BooleanResult(true);
        }));
        TreeChainRuntime runtime = runtime(components, "execution-1");
        CompiledChain chain = runtime.compile(definition(componentNode(
                "root", "value", Map.of(), Map.of("value", "output.mapped"))));
        NodeExecutionContext nodeContext = nodeContext(chain, options());

        runtime.executeNodeForTest(chain.root(), nodeContext);

        assertEquals("kept", nodeContext.context().get("vars.direct"));
        assertEquals(Map.of("mapped", true), nodeContext.context().output());
        assertEquals(true, nodeContext.nodeResult("root"));
    }

    @Test
    void mappingValidationFailureLeavesDirectWritesAndNodeResultUncommitted() {
        MutableComponentRegistry components = registry(component("value", request -> {
            request.vars().set("output.direct", "discard");
            return new BooleanResult(true);
        }));
        TreeChainRuntime runtime = runtime(components, "execution-1");
        CompiledChain chain = runtime.compile(definition(componentNode(
                "root", "value", Map.of(), Map.of("missing", "output.mapped"))));
        NodeExecutionContext nodeContext = nodeContext(chain, options());

        assertThrows(RuntimeFailure.class, () -> runtime.executeNodeForTest(chain.root(), nodeContext));

        assertEquals(Map.of(), nodeContext.context().output());
        assertFalse(nodeContext.nodeResults().containsKey("root"));
    }

    @Test
    void contextLimitFailureLeavesDirectMappedWritesAndNodeResultUncommitted() {
        MutableComponentRegistry components = registry(component("large", request -> {
            request.vars().set("output.direct", "discard");
            return new ValueResult("x".repeat(300));
        }));
        TreeChainRuntime runtime = runtime(components, "execution-1");
        ExecutionOptions options = optionsWithContextLimit(180);
        CompiledChain chain = runtime.compile(definition(componentNode(
                "root", "large", Map.of(), Map.of("value", "output.mapped"))));
        NodeExecutionContext nodeContext = nodeContext(chain, options);

        RuntimeFailure failure = assertThrows(
                RuntimeFailure.class,
                () -> runtime.executeNodeForTest(chain.root(), nodeContext));

        assertEquals(ErrorCodes.RUNTIME_CONTEXT_LIMIT, failure.code());
        assertEquals(Map.of(), nodeContext.context().output());
        assertFalse(nodeContext.nodeResults().containsKey("root"));
    }

    @Test
    void missingOutputMapSourceFailsStablyInsteadOfWritingNull() {
        MutableComponentRegistry components = registry(component(
                "value", request -> new ValueResult(Map.of("present", 1))));
        TreeChainRuntime runtime = runtime(components, "execution-1");
        CompiledChain chain = runtime.compile(definition(
                componentNode("root", "value", Map.of(), Map.of("missing", "output.value"))));

        ExecutionResult result = runtime.execute(chain, Map.of(), options());

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.COMPONENT_FAILED, result.error().code());
        assertEquals(Map.of(), result.output());
    }

    @Test
    void rejectsNonPlainJsonComponentWriteAsStableComponentFailure() {
        MutableComponentRegistry components = registry(component("unsafe-write", request -> {
            request.vars().set("output.value", Set.of("unsafe"));
            return VoidResult.INSTANCE;
        }));
        TreeChainRuntime runtime = runtime(components, "execution-1");
        CompiledChain chain = runtime.compile(definition(
                componentNode("root", "unsafe-write", Map.of(), Map.of())));

        ExecutionResult result = runtime.execute(chain, Map.of(), options());

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.COMPONENT_FAILED, result.error().code());
        assertEquals("root", result.error().nodeId());
        assertEquals("unsafe-write", result.error().componentCode());
    }

    @Test
    void componentOutputIsOwnedByResultAfterExecution() {
        AtomicReference<ComponentRequest> request = new AtomicReference<>();
        MutableComponentRegistry components = registry(component("write", componentRequest -> {
            request.set(componentRequest);
            componentRequest.vars().set("output.items", new ArrayList<>(List.of("original")));
            return VoidResult.INSTANCE;
        }));
        TreeChainRuntime runtime = runtime(components, "execution-1");
        CompiledChain chain = runtime.compile(definition(componentNode("root", "write", Map.of(), Map.of())));

        ExecutionResult result = runtime.execute(chain, Map.of(), options());
        request.get().vars().set("output.items", List.of("changed"));

        assertEquals(Map.of("items", List.of("original")), result.output());
        assertThrows(UnsupportedOperationException.class,
                () -> ((List<Object>) result.output().get("items")).add("late"));
    }

    @Test
    void finallyResultExceedingCumulativeContextLimitIsNotCommitted() {
        MutableComponentRegistry components = registry(
                component("body", request -> new ValueResult("a".repeat(800))),
                component("cleanup", request -> {
                    request.vars().set("output.cleanup", "discard");
                    return new ValueResult("b".repeat(600));
                }));
        TreeChainRuntime runtime = runtime(components, "execution-1");
        CompiledChain chain = runtime.compile(definition(tryFinallyNode("try",
                componentNode("body", "body", Map.of(), Map.of()),
                componentNode("cleanup", "cleanup", Map.of(), Map.of()))));
        NodeExecutionContext context = nodeContext(chain,
                optionsWithContextLimit(canonicalInitialStateBytes(Map.of()) + 1_100));

        RuntimeFailure failure = assertThrows(RuntimeFailure.class,
                () -> runtime.executeNodeForTest(chain.root(), context));

        assertEquals(ErrorCodes.RUNTIME_CONTEXT_LIMIT, failure.code());
        assertEquals("cleanup", failure.error().nodeId());
        assertEquals(Map.of("body", "a".repeat(800)), context.nodeResults());
        assertEquals(Map.of(), context.context().output());
    }

    @Test
    void componentAfterFinallyIncludesCleanupResultsInCumulativeLimit() {
        MutableComponentRegistry components = registry(
                component("value", request -> new ValueResult("a".repeat(400))),
                component("after", request -> {
                    request.vars().set("output.after", "discard");
                    return new ValueResult("b".repeat(400));
                }));
        TreeChainRuntime runtime = runtime(components, "execution-1");
        CompiledChain chain = runtime.compile(definition(thenNode("root",
                tryFinallyNode("try", componentNode("body", "value", Map.of(), Map.of()),
                        componentNode("cleanup", "value", Map.of(), Map.of())),
                componentNode("after", "after", Map.of(), Map.of()))));
        NodeExecutionContext context = nodeContext(chain,
                optionsWithContextLimit(canonicalInitialStateBytes(Map.of()) + 1_000));

        RuntimeFailure failure = assertThrows(RuntimeFailure.class,
                () -> runtime.executeNodeForTest(chain.root(), context));

        assertEquals(ErrorCodes.RUNTIME_CONTEXT_LIMIT, failure.code());
        assertEquals("after", failure.error().nodeId());
        assertEquals(Map.of("body", "a".repeat(400), "cleanup", "a".repeat(400)), context.nodeResults());
        assertEquals(Map.of(), context.context().output());
    }

    private static NodeDefinition tryFinallyNode(String id, NodeDefinition body, NodeDefinition finallyBody) {
        return new NodeDefinition(id, NodeType.TRY, null, List.of(), body, null, null, null,
                Map.of(), null, null, finallyBody, List.of(), null, null, Map.of(), null, null, null, null,
                null, null, null, Map.of(), Map.of(), null, null, null, null, Map.of(), null);
    }

    private static long canonicalInitialStateBytes(Map<String, Object> input) {
        Map<String, Object> state = new java.util.LinkedHashMap<>();
        state.put("input", input);
        state.put("vars", Map.of());
        state.put("output", Map.of());
        state.put("meta", Map.of(
                "executionId", "execution-1",
                "chainCode", "chain",
                "chainVersion", "1",
                "startedAt", NOW.toString()
        ));
        state.put("nodeResults", Map.of());
        return CanonicalJsonSize.utf8Bytes(state, null);
    }

    private static ExecutionOptions optionsWithContextLimit(long maxContextBytes) {
        ExecutionLimits defaults = ExecutionLimits.defaults();
        ExecutionLimits limits = new ExecutionLimits(
                defaults.timeoutMs(), defaults.maxIterations(), defaults.maxParallelism(),
                defaults.maxDepth(), defaults.maxNodeExecutions(), maxContextBytes);
        return new ExecutionOptions(
                null,
                TraceSink.noop(), new CancellationSource(), Clock.fixed(NOW, ZoneOffset.UTC), null, limits);
    }

    private static NodeExecutionContext nodeContext(CompiledChain chain, ExecutionOptions options) {
        ExecutionLimits limits = options.limitsOverride() == null ? chain.limits() : options.limitsOverride();
        var budget = new com.yicore.runtime.budget.ExecutionBudget(limits);
        return new NodeExecutionContext(
                "execution-1",
                chain,
                new DefaultExecutionContext(Map.of(), Map.of(), Map.of(
                        "executionId", "execution-1",
                        "chainCode", chain.code(),
                        "chainVersion", chain.version(),
                        "startedAt", NOW.toString()
                )),
                budget,
                budget.rootPath(),
                options,
                TraceSink.noop(),
                new MutableComponentRegistry(),
                null,
                options.cancellationToken(),
                com.yicore.runtime.budget.Deadline.after(
                        java.time.Duration.ofMillis(limits.timeoutMs()), options.clock())
        );
    }

    private static ExecutionOptions options() {
        return new ExecutionOptions(
                null,
                TraceSink.noop(), new CancellationSource(), Clock.fixed(NOW, ZoneOffset.UTC), null, null);
    }

    private static TreeChainRuntime runtime(MutableComponentRegistry components, String executionId) {
        return new TreeChainRuntime(
                new DefaultRuntimeCompiler(components, (code, version) -> null),
                components,
                () -> executionId
        );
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

    private static NodeDefinition tryNode(
            String id,
            NodeDefinition body,
            NodeDefinition catchBody,
            List<String> catchMatch
    ) {
        return new NodeDefinition(id, NodeType.TRY, null, List.of(), body, null, null, null,
                Map.of(), null, catchBody, null, catchMatch, "caught", null, Map.of(), null, null, null, null,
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

    private static final class ComponentExpiryClock extends Clock {
        private final Instant base;
        private final int expirationCall;
        private final AtomicInteger calls = new AtomicInteger();

        private ComponentExpiryClock(Instant base) {
            this(base, 5);
        }

        private ComponentExpiryClock(Instant base, int expirationCall) {
            this.base = base;
            this.expirationCall = expirationCall;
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
            return calls.incrementAndGet() >= expirationCall ? base.plusMillis(1) : base;
        }
    }

    @FunctionalInterface
    private interface ThrowingExecution {
        ComponentResult execute(ComponentRequest request) throws Exception;
    }
}
