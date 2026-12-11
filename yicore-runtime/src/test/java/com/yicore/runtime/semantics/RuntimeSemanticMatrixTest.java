/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.semantics;

import com.yicore.runtime.budget.CancellationSource;
import com.yicore.runtime.budget.CancellationToken;
import com.yicore.runtime.compile.CompileException;
import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.component.VoidResult;
import com.yicore.runtime.error.ErrorCategory;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.error.ExecutionError;
import com.yicore.runtime.error.RuntimeFailure;
import com.yicore.runtime.execute.ExecutionResult;
import com.yicore.runtime.execute.ExecutionStatus;
import com.yicore.runtime.ir.ChainDefinition;
import com.yicore.runtime.ir.ExecutionLimits;
import com.yicore.runtime.ir.IrCodec;
import com.yicore.runtime.ir.IrDocument;
import com.yicore.runtime.ir.MergePolicy;
import com.yicore.runtime.ir.NodeDefinition;
import com.yicore.runtime.ir.ResiliencePolicy;
import com.yicore.runtime.ir.UiMetadata;
import org.junit.jupiter.api.DynamicContainer;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.function.Executable;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.stream.Stream;

import static com.yicore.runtime.semantics.RuntimeIrFixture.action;
import static com.yicore.runtime.semantics.RuntimeIrFixture.breakNode;
import static com.yicore.runtime.semantics.RuntimeIrFixture.componentNode;
import static com.yicore.runtime.semantics.RuntimeIrFixture.document;
import static com.yicore.runtime.semantics.RuntimeIrFixture.forNode;
import static com.yicore.runtime.semantics.RuntimeIrFixture.haltNode;
import static com.yicore.runtime.semantics.RuntimeIrFixture.harness;
import static com.yicore.runtime.semantics.RuntimeIrFixture.ifNode;
import static com.yicore.runtime.semantics.RuntimeIrFixture.iteratorNode;
import static com.yicore.runtime.semantics.RuntimeIrFixture.options;
import static com.yicore.runtime.semantics.RuntimeIrFixture.preNode;
import static com.yicore.runtime.semantics.RuntimeIrFixture.rule;
import static com.yicore.runtime.semantics.RuntimeIrFixture.switchNode;
import static com.yicore.runtime.semantics.RuntimeIrFixture.thenNode;
import static com.yicore.runtime.semantics.RuntimeIrFixture.tryNode;
import static com.yicore.runtime.semantics.RuntimeIrFixture.variable;
import static com.yicore.runtime.semantics.RuntimeIrFixture.whenNode;
import static com.yicore.runtime.semantics.RuntimeIrFixture.whileNode;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrowsExactly;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuntimeSemanticMatrixTest {

    @TestFactory
    Stream<DynamicNode> runtimeSemanticMatrix() {
        return Stream.of(
                DynamicContainer.dynamicContainer("顺序与选择语义", Stream.of(
                        DynamicTest.dynamicTest("THEN / success preserves IR order", this::thenSuccess),
                        DynamicTest.dynamicTest("THEN / failure stops later nodes", this::thenFailure),
                        DynamicTest.dynamicTest("THEN / empty boundary is a no-op", this::thenEmptyBoundary),
                        DynamicTest.dynamicTest("PRE / success shares context with body", this::preSuccess),
                        DynamicTest.dynamicTest("PRE / failure skips body", this::preFailure),
                        DynamicTest.dynamicTest("IF / selected branch and missing else boundary", this::ifSelection),
                        DynamicTest.dynamicTest("IF / type mismatch fails stably", this::ifFailure),
                        DynamicTest.dynamicTest("SWITCH / case, default, and no-match boundary", this::switchSelection)
                )),
                DynamicContainer.dynamicContainer("循环与控制语义", Stream.of(
                        DynamicTest.dynamicTest("FOR / success and zero boundary", this::forSemantics),
                        DynamicTest.dynamicTest("FOR / invalid path value fails stably", this::forFailure),
                        DynamicTest.dynamicTest("WHILE / repeated evaluation and false boundary", this::whileSemantics),
                        DynamicTest.dynamicTest("ITERATOR / list order and empty boundary", this::iteratorSemantics),
                        DynamicTest.dynamicTest("BREAK / exits nearest loop only", this::breakSemantics)
                )),
                DynamicContainer.dynamicContainer("并发与合并语义", Stream.of(
                        DynamicTest.dynamicTest("WHEN ALL WAIT_ALL / success merges patches", this::whenAllSuccess),
                        DynamicTest.dynamicTest("WHEN ALL WAIT_ALL / failure uses IR-order primary", this::whenAllFailure),
                        DynamicTest.dynamicTest("WHEN ALL FAIL_FAST / cancels sibling", this::whenFailFast),
                        DynamicTest.dynamicTest("WHEN ANY / later success wins", this::whenAnySuccess),
                        DynamicTest.dynamicTest("WHEN ANY / all failures use IR-order primary", this::whenAnyFailure),
                        DynamicTest.dynamicTest("WHEN FIRST_COMPLETED / first failure wins", this::whenFirstFailure),
                        DynamicTest.dynamicTest("WHEN FIRST_COMPLETED / first success wins", this::whenFirstSuccess),
                        DynamicTest.dynamicTest("merge FIRST / follows child index",
                                () -> mergePolicy(MergePolicy.FIRST, 1)),
                        DynamicTest.dynamicTest("merge LAST / follows child index",
                                () -> mergePolicy(MergePolicy.LAST, 2)),
                        DynamicTest.dynamicTest("merge LIST / follows child index",
                                () -> mergePolicy(MergePolicy.LIST, List.of(1, 2))),
                        DynamicTest.dynamicTest("merge SUM / follows child index",
                                () -> mergePolicy(MergePolicy.SUM, new BigDecimal("3"))),
                        DynamicTest.dynamicTest("merge REJECT / duplicate writes fail atomically",
                                this::mergeReject)
                )),
                DynamicContainer.dynamicContainer("异常、终止与调用语义", Stream.of(
                        DynamicTest.dynamicTest("TRY / catch match exposes scoped error", this::catchMatch),
                        DynamicTest.dynamicTest("TRY / catch miss rethrows primary error", this::catchMiss),
                        DynamicTest.dynamicTest("FINALLY / success retains cleanup output", this::finallySuccess),
                        DynamicTest.dynamicTest("FINALLY / dual failure suppresses cleanup error",
                                this::finallyFailure),
                        DynamicTest.dynamicTest("FINALLY / cancellation still runs cleanup",
                                this::finallyCancellation),
                        DynamicTest.dynamicTest("FINALLY / BREAK still runs cleanup", this::finallyBreak),
                        DynamicTest.dynamicTest("FINALLY / HALT still runs cleanup", this::finallyHalt),
                        DynamicTest.dynamicTest("retry / retryable third attempt succeeds", this::retrySemantics),
                        DynamicTest.dynamicTest("timeout / timed attempt is interrupted", this::timeoutSemantics),
                        DynamicTest.dynamicTest("cancel / cooperative cancellation maps status", this::cancelSemantics)
                ))
        );
    }

    @TestFactory
    Stream<DynamicTest> malformedIrNeverLeaksParserOrJavaExceptions() {
        IrCodec codec = new IrCodec();
        List<MalformedIr> corpus = List.of(
                new MalformedIr("empty text", ""),
                new MalformedIr("truncated object", "{\"schemaVersion\":\"1.1\",\"chain\":"),
                new MalformedIr("array root", "[]"),
                new MalformedIr("missing schema", "{\"chain\":{\"code\":\"bad\"}}"),
                new MalformedIr("wrong schema", "{\"schemaVersion\":\"2.0\"}"),
                new MalformedIr("unknown node type", """
                        {"schemaVersion":"1.1","chain":{"code":"bad","version":"1",
                        "root":{"id":"root","type":"UNKNOWN"}}}
                        """),
                new MalformedIr("duplicate field", """
                        {"schemaVersion":"1.1","schemaVersion":"1.1",
                        "chain":{"code":"bad","version":"1","root":{"id":"root","type":"THEN"}}}
                        """),
                new MalformedIr("wrong field shape", """
                        {"schemaVersion":"1.1","chain":[]}
                        """)
        );

        return corpus.stream().map(sample -> DynamicTest.dynamicTest(sample.name(), () -> {
            CompileException failure = assertThrowsExactly(
                    CompileException.class,
                    () -> codec.decode(sample.json())
            );

            assertEquals(ErrorCodes.COMPILE_SCHEMA, failure.code());
            assertFalse(failure.getMessage().contains("com.fasterxml"));
            assertFalse(failure.getMessage().contains("java.lang"));
        }));
    }

    @TestFactory
    Stream<DynamicTest> compilerRobustnessUsesExactCompileCategories() {
        RuntimeIrFixture.Harness empty = harness();
        List<CompilerCase> cases = List.of(
                new CompilerCase("missing root", ErrorCodes.COMPILE_SCHEMA, () ->
                        empty.compiler().compile(new IrDocument(
                                "1.1",
                                new ChainDefinition("bad", "bad", "1", null, List.of()),
                                ExecutionLimits.defaults(),
                                UiMetadata.empty()
                        ))),
                new CompilerCase("missing component", ErrorCodes.COMPILE_REFERENCE, () ->
                        empty.compiler().compile(document(
                                "bad", "1", componentNode("root", "missing")
                        ))),
                new CompilerCase("BREAK outside loop", ErrorCodes.COMPILE_SCHEMA, () ->
                        empty.compiler().compile(document("bad", "1", breakNode("break")))),
                new CompilerCase("missing child reference", ErrorCodes.COMPILE_REFERENCE, () ->
                        empty.compiler().compile(document(
                                "bad", "1",
                                new com.fasterxml.jackson.databind.ObjectMapper().convertValue(Map.of("id", "ref", "type", "COMPONENT_REF", "componentRef", Map.of("code", "missing", "version", "1")), NodeDefinition.class)
                        )))
        );

        return cases.stream().map(testCase -> DynamicTest.dynamicTest(testCase.name(), () -> {
            CompileException failure = assertThrowsExactly(CompileException.class, testCase.compilation());

            assertEquals(testCase.code(), failure.code());
            assertFalse(failure.getMessage().contains("java.lang"));
        }));
    }

    private void thenSuccess() {
        List<String> calls = new ArrayList<>();
        RuntimeIrFixture.Harness harness = harness(
                action("first", request -> {
                    calls.add("first");
                    request.vars().set("vars.value", "ready");
                    return VoidResult.INSTANCE;
                }),
                action("second", request -> {
                    calls.add("second:" + request.input().get("vars.value"));
                    request.vars().set("output.value", request.input().get("vars.value"));
                    return VoidResult.INSTANCE;
                })
        );

        ExecutionResult result = harness.execute(harness.compile(thenNode(
                "root", componentNode("first-node", "first"), componentNode("second-node", "second")
        )), Map.of());

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(List.of("first", "second:ready"), calls);
        assertEquals(Map.of("value", "ready"), result.output());
    }

    private void thenFailure() {
        AtomicInteger laterCalls = new AtomicInteger();
        RuntimeIrFixture.Harness harness = harness(
                action("fail", request -> {
                    throw new IllegalStateException("private");
                }),
                action("later", request -> {
                    laterCalls.incrementAndGet();
                    return VoidResult.INSTANCE;
                })
        );

        ExecutionResult result = harness.execute(harness.compile(thenNode(
                "root", componentNode("fail-node", "fail"), componentNode("later-node", "later")
        )), Map.of());

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.COMPONENT_FAILED, result.error().code());
        assertEquals("fail-node", result.error().nodeId());
        assertEquals(0, laterCalls.get());
    }

    private void thenEmptyBoundary() {
        RuntimeIrFixture.Harness harness = harness();

        ExecutionResult result = harness.execute(harness.compile(thenNode("root")), Map.of());

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(Map.of(), result.output());
    }

    private void preSuccess() {
        RuntimeIrFixture.Harness harness = harness(
                action("prepare", request -> {
                    request.vars().set("vars.prepared", "yes");
                    return VoidResult.INSTANCE;
                }),
                action("body", request -> {
                    request.vars().set("output.prepared", request.input().get("vars.prepared"));
                    return VoidResult.INSTANCE;
                })
        );

        ExecutionResult result = harness.execute(harness.compile(preNode(
                "pre", componentNode("prepare-node", "prepare"), componentNode("body-node", "body")
        )), Map.of());

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(Map.of("prepared", "yes"), result.output());
    }

    private void preFailure() {
        AtomicInteger bodyCalls = new AtomicInteger();
        RuntimeIrFixture.Harness harness = harness(
                action("fail", request -> {
                    throw new IllegalStateException("private");
                }),
                action("body", request -> {
                    bodyCalls.incrementAndGet();
                    return VoidResult.INSTANCE;
                })
        );

        ExecutionResult result = harness.execute(harness.compile(preNode(
                "pre", componentNode("fail-node", "fail"), componentNode("body-node", "body")
        )), Map.of());

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(0, bodyCalls.get());
    }

    private void ifSelection() {
        RuntimeIrFixture.Harness harness = harness(
                action("selected", request -> {
                    request.vars().set("output.selected", true);
                    return VoidResult.INSTANCE;
                }),
                action("other", request -> {
                    request.vars().set("output.other", true);
                    return VoidResult.INSTANCE;
                })
        );
        CompiledChain selected = harness.compile(ifNode(
                "if", rule("$.input.ready", "EQ", true),
                componentNode("selected-node", "selected"), componentNode("other-node", "other")
        ));
        CompiledChain noElse = harness.compile(ifNode(
                "if-boundary", rule("$.input.ready", "EQ", true),
                componentNode("selected-boundary", "selected"), null
        ));

        ExecutionResult trueResult = harness.execute(selected, Map.of("ready", true));
        ExecutionResult falseBoundary = harness.execute(noElse, Map.of("ready", false));

        assertEquals(Map.of("selected", true), trueResult.output());
        assertEquals(ExecutionStatus.SUCCEEDED, falseBoundary.status());
        assertEquals(Map.of(), falseBoundary.output());
    }

    private void ifFailure() {
        RuntimeIrFixture.Harness harness = harness();
        CompiledChain chain = harness.compile(ifNode(
                "if", rule("$.input.value", "GT", 1), thenNode("then"), null
        ));

        ExecutionResult result = harness.execute(chain, Map.of("value", "not-a-number"));

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.RUNTIME_CONDITION, result.error().code());
        assertEquals("if", result.error().nodeId());
    }

    private void switchSelection() {
        RuntimeIrFixture.Harness harness = harness(
                action("premium", request -> {
                    request.vars().set("output.selected", "premium");
                    return VoidResult.INSTANCE;
                }),
                action("fallback", request -> {
                    request.vars().set("output.selected", "fallback");
                    return VoidResult.INSTANCE;
                })
        );
        Map<String, NodeDefinition> cases = new LinkedHashMap<>();
        cases.put("premium", componentNode("premium-node", "premium"));
        CompiledChain withDefault = harness.compile(switchNode(
                "switch", "$.input.tier", cases, componentNode("default-node", "fallback")
        ));
        CompiledChain noDefault = harness.compile(switchNode(
                "switch-boundary", "$.input.tier", cases, null
        ));

        ExecutionResult matched = harness.execute(withDefault, Map.of("tier", "premium"));
        ExecutionResult fallback = harness.execute(withDefault, Map.of("tier", "unknown"));
        ExecutionResult noOp = harness.execute(noDefault, Map.of("tier", "unknown"));

        assertEquals(Map.of("selected", "premium"), matched.output());
        assertEquals(Map.of("selected", "fallback"), fallback.output());
        assertEquals(ExecutionStatus.SUCCEEDED, noOp.status());
        assertEquals(Map.of(), noOp.output());
    }

    private void forSemantics() {
        List<Object> indexes = new ArrayList<>();
        RuntimeIrFixture.Harness harness = harness(action("observe", request -> {
            indexes.add(request.input().get("loop.index"));
            return VoidResult.INSTANCE;
        }));

        ExecutionResult repeated = harness.execute(harness.compile(forNode(
                "loop", 2, componentNode("body", "observe")
        )), Map.of());
        ExecutionResult empty = harness.execute(harness.compile(forNode(
                "empty-loop", 0, componentNode("empty-body", "observe")
        )), Map.of());

        assertEquals(ExecutionStatus.SUCCEEDED, repeated.status());
        assertEquals(ExecutionStatus.SUCCEEDED, empty.status());
        assertEquals(List.of(0, 1), indexes);
    }

    private void forFailure() {
        RuntimeIrFixture.Harness harness = harness(action("noop", request -> VoidResult.INSTANCE));
        CompiledChain chain = harness.compile(forNode(
                "loop", "$.input.times", componentNode("body", "noop")
        ));

        ExecutionResult result = harness.execute(chain, Map.of("times", -1));

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.RUNTIME_LOOP, result.error().code());
        assertEquals("loop", result.error().nodeId());
    }

    private void whileSemantics() {
        AtomicInteger falseBodyCalls = new AtomicInteger();
        RuntimeIrFixture.Harness harness = harness(
                action("init", request -> {
                    request.vars().set("vars.count", 0);
                    return VoidResult.INSTANCE;
                }),
                action("increment", request -> {
                    int count = request.input().get("vars.count", Integer.class) + 1;
                    request.vars().set("vars.count", count);
                    request.vars().set("output.count", count);
                    return VoidResult.INSTANCE;
                }),
                action("false-body", request -> {
                    falseBodyCalls.incrementAndGet();
                    return VoidResult.INSTANCE;
                })
        );
        CompiledChain repeated = harness.compile(thenNode(
                "root",
                componentNode("init-node", "init"),
                whileNode("loop", rule("$.vars.count", "LT", 3), componentNode("body", "increment"))
        ));
        CompiledChain falseBoundary = harness.compile(whileNode(
                "false-loop", rule("$.input.ready", "EQ", true), componentNode("false-body", "false-body")
        ));

        ExecutionResult repeatedResult = harness.execute(repeated, Map.of());
        ExecutionResult falseResult = harness.execute(falseBoundary, Map.of("ready", false));

        assertEquals(Map.of("count", 3), repeatedResult.output());
        assertEquals(ExecutionStatus.SUCCEEDED, falseResult.status());
        assertEquals(0, falseBodyCalls.get());
    }

    private void iteratorSemantics() {
        List<Object> observed = new ArrayList<>();
        RuntimeIrFixture.Harness harness = harness(action("observe", request -> {
            observed.add(request.input().get("loop.item"));
            return VoidResult.INSTANCE;
        }));
        CompiledChain chain = harness.compile(iteratorNode(
                "iterator", "$.input.items", componentNode("body", "observe")
        ));

        ExecutionResult values = harness.execute(chain, Map.of("items", List.of("a", "b")));
        ExecutionResult empty = harness.execute(chain, Map.of("items", List.of()));

        assertEquals(ExecutionStatus.SUCCEEDED, values.status());
        assertEquals(ExecutionStatus.SUCCEEDED, empty.status());
        assertEquals(List.of("a", "b"), observed);
    }

    private void breakSemantics() {
        AtomicInteger outerContinuations = new AtomicInteger();
        RuntimeIrFixture.Harness harness = harness(action("after-inner", request -> {
            outerContinuations.incrementAndGet();
            return VoidResult.INSTANCE;
        }));
        NodeDefinition inner = forNode("inner", 2, breakNode("break-inner"));
        NodeDefinition outer = forNode("outer", 2, thenNode(
                "outer-body", inner, componentNode("after-inner-node", "after-inner")
        ));

        ExecutionResult result = harness.execute(harness.compile(outer), Map.of());

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(2, outerContinuations.get());
    }

    private void whenAllSuccess() throws Exception {
        CyclicBarrier ready = new CyclicBarrier(2);
        RuntimeIrFixture.Harness harness = harness(
                action("left", Set.of("output.left"), request -> {
                    ready.await(2, TimeUnit.SECONDS);
                    request.vars().set("output.left", "L");
                    return VoidResult.INSTANCE;
                }),
                action("right", Set.of("output.right"), request -> {
                    ready.await(2, TimeUnit.SECONDS);
                    request.vars().set("output.right", "R");
                    return VoidResult.INSTANCE;
                })
        );

        ExecutionResult result = harness.execute(harness.compile(whenNode(
                "parallel", "ALL", "WAIT_ALL",
                componentNode("left-node", "left"), componentNode("right-node", "right")
        )), Map.of());

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(Map.of("left", "L", "right", "R"), result.output());
    }

    private void whenAllFailure() {
        CyclicBarrier ready = new CyclicBarrier(2);
        RuntimeIrFixture.Harness harness = harness(
                action("first", request -> {
                    ready.await(2, TimeUnit.SECONDS);
                    LockSupport.parkNanos(300_000);
                    throw new IllegalStateException("first private");
                }),
                action("second", request -> {
                    ready.await(2, TimeUnit.SECONDS);
                    throw new IllegalArgumentException("second private");
                })
        );

        ExecutionResult result = harness.execute(harness.compile(whenNode(
                "parallel", "ALL", "WAIT_ALL",
                componentNode("first-node", "first"), componentNode("second-node", "second")
        )), Map.of());

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals("first-node", result.error().nodeId());
        assertEquals("second-node", result.error().suppressedErrors().getFirst().nodeId());
    }

    private void whenFailFast() {
        CountDownLatch slowStarted = new CountDownLatch(1);
        AtomicBoolean cancellationObserved = new AtomicBoolean();
        RuntimeIrFixture.Harness harness = harness(
                action("slow", request -> {
                    slowStarted.countDown();
                    try {
                        awaitCancellation(request.cancellation(), "slow-node");
                    } finally {
                        cancellationObserved.set(request.cancellation().isCancelled());
                    }
                    return VoidResult.INSTANCE;
                }),
                action("fail", request -> {
                    assertLatch(slowStarted);
                    throw new IllegalStateException("private");
                })
        );

        ExecutionResult result = harness.execute(harness.compile(whenNode(
                "parallel", "ALL", "FAIL_FAST",
                componentNode("slow-node", "slow"), componentNode("fail-node", "fail")
        )), Map.of());

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals("fail-node", result.error().nodeId());
        assertTrue(cancellationObserved.get());
    }

    private void whenAnySuccess() {
        CountDownLatch failureStarted = new CountDownLatch(1);
        RuntimeIrFixture.Harness harness = harness(
                action("fail", request -> {
                    failureStarted.countDown();
                    throw new IllegalStateException("private");
                }),
                action("success", Set.of("output.winner"), request -> {
                    assertLatch(failureStarted);
                    request.vars().set("output.winner", true);
                    return VoidResult.INSTANCE;
                })
        );

        ExecutionResult result = harness.execute(harness.compile(whenNode(
                "parallel", "ANY", "WAIT_ALL",
                componentNode("fail-node", "fail"), componentNode("success-node", "success")
        )), Map.of());

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(Map.of("winner", true), result.output());
    }

    private void whenAnyFailure() {
        RuntimeIrFixture.Harness harness = harness(
                action("first", request -> {
                    LockSupport.parkNanos(200_000);
                    throw new IllegalStateException("first");
                }),
                action("second", request -> {
                    throw new IllegalStateException("second");
                })
        );

        ExecutionResult result = harness.execute(harness.compile(whenNode(
                "parallel", "ANY", "WAIT_ALL",
                componentNode("first-node", "first"), componentNode("second-node", "second")
        )), Map.of());

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals("first-node", result.error().nodeId());
        assertEquals("second-node", result.error().suppressedErrors().getFirst().nodeId());
    }

    private void whenFirstFailure() {
        CountDownLatch slowStarted = new CountDownLatch(1);
        AtomicBoolean cancelled = new AtomicBoolean();
        RuntimeIrFixture.Harness harness = harness(
                action("slow", request -> {
                    slowStarted.countDown();
                    try {
                        awaitCancellation(request.cancellation(), "slow-node");
                    } finally {
                        cancelled.set(request.cancellation().isCancelled());
                    }
                    return VoidResult.INSTANCE;
                }),
                action("fail", request -> {
                    assertLatch(slowStarted);
                    throw new IllegalStateException("private");
                })
        );

        ExecutionResult result = harness.execute(harness.compile(whenNode(
                "parallel", "FIRST_COMPLETED", "FAIL_FAST",
                componentNode("slow-node", "slow"), componentNode("fast-node", "fail")
        )), Map.of());

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals("fast-node", result.error().nodeId());
        assertTrue(cancelled.get());
    }

    private void whenFirstSuccess() {
        CountDownLatch slowStarted = new CountDownLatch(1);
        AtomicBoolean cancelled = new AtomicBoolean();
        RuntimeIrFixture.Harness harness = harness(
                action("slow", request -> {
                    slowStarted.countDown();
                    try {
                        awaitCancellation(request.cancellation(), "slow-node");
                    } finally {
                        cancelled.set(request.cancellation().isCancelled());
                    }
                    return VoidResult.INSTANCE;
                }),
                action("success", Set.of("output.winner"), request -> {
                    assertLatch(slowStarted);
                    request.vars().set("output.winner", "fast");
                    return VoidResult.INSTANCE;
                })
        );

        ExecutionResult result = harness.execute(harness.compile(whenNode(
                "parallel", "FIRST_COMPLETED", "WAIT_ALL",
                componentNode("slow-node", "slow"), componentNode("fast-node", "success")
        )), Map.of());

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(Map.of("winner", "fast"), result.output());
        assertTrue(cancelled.get());
    }

    private void mergePolicy(MergePolicy policy, Object expected) {
        CyclicBarrier ready = new CyclicBarrier(2);
        RuntimeIrFixture.Harness harness = harness(
                action("first", Set.of("output.value"), request -> {
                    ready.await(2, TimeUnit.SECONDS);
                    LockSupport.parkNanos(250_000);
                    request.vars().set("output.value", 1);
                    return VoidResult.INSTANCE;
                }),
                action("second", Set.of("output.value"), request -> {
                    ready.await(2, TimeUnit.SECONDS);
                    request.vars().set("output.value", 2);
                    return VoidResult.INSTANCE;
                })
        );
        CompiledChain chain = harness.compile(
                "merge-" + policy.name().toLowerCase(),
                "1",
                whenNode("parallel", "ALL", "WAIT_ALL",
                        componentNode("first-node", "first"), componentNode("second-node", "second")),
                List.of(variable("output.value", policy)),
                ExecutionLimits.defaults()
        );

        ExecutionResult result = harness.execute(chain, Map.of());

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(expected, result.output().get("value"));
    }

    private void mergeReject() {
        RuntimeIrFixture.Harness harness = harness(
                action("first", request -> {
                    request.vars().set("output.value", 1);
                    return VoidResult.INSTANCE;
                }),
                action("second", request -> {
                    request.vars().set("output.value", 2);
                    return VoidResult.INSTANCE;
                })
        );

        ExecutionResult result = harness.execute(harness.compile(whenNode(
                "parallel", "ALL", "WAIT_ALL",
                componentNode("first-node", "first"), componentNode("second-node", "second")
        )), Map.of());

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.RUNTIME_WRITE_CONFLICT, result.error().code());
        assertEquals(Map.of(), result.output());
    }

    private void catchMatch() {
        AtomicReference<Object> caughtCode = new AtomicReference<>();
        AtomicBoolean readOnly = new AtomicBoolean();
        RuntimeIrFixture.Harness harness = harness(
                action("fail", request -> {
                    throw new IllegalStateException("private");
                }),
                action("catch", request -> {
                    caughtCode.set(request.input().get("failure.code"));
                    try {
                        request.vars().set("failure.code", "changed");
                    } catch (IllegalArgumentException expected) {
                        readOnly.set(true);
                    }
                    request.vars().set("output.caught", true);
                    return VoidResult.INSTANCE;
                })
        );

        ExecutionResult result = harness.execute(harness.compile(tryNode(
                "try", componentNode("fail-node", "fail"), componentNode("catch-node", "catch"),
                List.of("YC-COMPONENT-*"), "failure", null
        )), Map.of());

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(ErrorCodes.COMPONENT_FAILED, caughtCode.get());
        assertTrue(readOnly.get());
        assertEquals(Map.of("caught", true), result.output());
    }

    private void catchMiss() {
        AtomicInteger catchCalls = new AtomicInteger();
        RuntimeIrFixture.Harness harness = harness(
                action("fail", request -> {
                    throw new IllegalStateException("private");
                }),
                action("catch", request -> {
                    catchCalls.incrementAndGet();
                    return VoidResult.INSTANCE;
                })
        );

        ExecutionResult result = harness.execute(harness.compile(tryNode(
                "try", componentNode("fail-node", "fail"), componentNode("catch-node", "catch"),
                List.of("YC-RUNTIME-*"), "failure", null
        )), Map.of());

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.COMPONENT_FAILED, result.error().code());
        assertEquals(0, catchCalls.get());
    }

    private void finallySuccess() {
        RuntimeIrFixture.Harness harness = harness(
                action("success", request -> VoidResult.INSTANCE),
                action("cleanup", request -> {
                    request.vars().set("output.cleaned", true);
                    return VoidResult.INSTANCE;
                })
        );

        ExecutionResult result = harness.execute(harness.compile(tryNode(
                "try", componentNode("body", "success"), null, List.of(), null,
                componentNode("finally", "cleanup")
        )), Map.of());

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(Map.of("cleaned", true), result.output());
    }

    private void finallyFailure() {
        RuntimeIrFixture.Harness harness = harness(
                action("body-fail", request -> {
                    throw new IllegalStateException("body private");
                }),
                action("cleanup-fail", request -> {
                    throw new IllegalStateException("cleanup private");
                })
        );

        ExecutionResult result = harness.execute(harness.compile(tryNode(
                "try", componentNode("body", "body-fail"), null, List.of(), null,
                componentNode("finally", "cleanup-fail")
        )), Map.of());

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals("body", result.error().nodeId());
        assertEquals(1, result.error().suppressedErrors().size());
        assertEquals("finally", result.error().suppressedErrors().getFirst().nodeId());
    }

    private void finallyCancellation() {
        CancellationSource cancellation = new CancellationSource();
        RuntimeIrFixture.Harness harness = harness(
                action("cancel", request -> {
                    cancellation.cancel("stop");
                    request.cancellation().throwIfCancelled("cancel-node");
                    return VoidResult.INSTANCE;
                }),
                action("cleanup", request -> {
                    request.vars().set("output.cleaned", true);
                    return VoidResult.INSTANCE;
                })
        );
        CompiledChain chain = harness.compile(tryNode(
                "try", componentNode("cancel-node", "cancel"), null, List.of(), null,
                componentNode("finally", "cleanup")
        ));

        ExecutionResult result = harness.runtime().execute(
                chain,
                Map.of(),
                options(cancellation, Clock.fixed(RuntimeIrFixture.NOW, ZoneOffset.UTC), null, null)
        );

        assertEquals(ExecutionStatus.CANCELLED, result.status());
        assertEquals(Map.of("cleaned", true), result.output());
    }

    private void finallyBreak() {
        AtomicInteger cleanupCalls = new AtomicInteger();
        RuntimeIrFixture.Harness harness = harness(action("cleanup", request -> {
            cleanupCalls.incrementAndGet();
            return VoidResult.INSTANCE;
        }));
        NodeDefinition loop = forNode("loop", 1, tryNode(
                "try", breakNode("break"), null, List.of(), null,
                componentNode("finally", "cleanup")
        ));

        ExecutionResult result = harness.execute(harness.compile(loop), Map.of());

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(1, cleanupCalls.get());
    }

    private void finallyHalt() {
        RuntimeIrFixture.Harness harness = harness(action("cleanup", request -> {
            request.vars().set("output.cleaned", true);
            return VoidResult.INSTANCE;
        }));

        ExecutionResult result = harness.execute(harness.compile(tryNode(
                "try", haltNode("halt", "SUCCESS"), null, List.of(), null,
                componentNode("finally", "cleanup")
        )), Map.of());

        assertEquals(ExecutionStatus.HALTED, result.status());
        assertNull(result.error());
        assertEquals(Map.of("cleaned", true), result.output());
    }

    private void retrySemantics() {
        AtomicInteger calls = new AtomicInteger();
        RuntimeIrFixture.Harness harness = harness(action("flaky", request -> {
            if (calls.incrementAndGet() < 3) {
                throw retryableFailure(request.nodeId(), "flaky");
            }
            request.vars().set("output.done", true);
            return VoidResult.INSTANCE;
        }));

        ExecutionResult result = harness.execute(harness.compile(componentNode(
                "flaky-node", "flaky", new ResiliencePolicy(0, 2, 0)
        )), Map.of());

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(3, calls.get());
        assertEquals(Map.of("done", true), result.output());
    }

    private void timeoutSemantics() {
        AtomicBoolean interrupted = new AtomicBoolean();
        RuntimeIrFixture.Harness harness = harness(action("slow", request -> {
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException expected) {
                interrupted.set(true);
                Thread.currentThread().interrupt();
            }
            request.vars().set("output.late", true);
            return VoidResult.INSTANCE;
        }));

        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
            ExecutionResult result = harness.execute(harness.compile(componentNode(
                    "slow-node", "slow", new ResiliencePolicy(40, 0, 0)
            )), Map.of());

            assertEquals(ExecutionStatus.TIMED_OUT, result.status());
            assertEquals(ErrorCodes.RUNTIME_TIMEOUT, result.error().code());
            assertTrue(interrupted.get());
            assertEquals(Map.of(), result.output());
        });
    }

    private void cancelSemantics() {
        CancellationSource cancellation = new CancellationSource();
        RuntimeIrFixture.Harness harness = harness(action("cancel", request -> {
            cancellation.cancel("requested");
            request.cancellation().throwIfCancelled("cancel-node");
            return VoidResult.INSTANCE;
        }));
        CompiledChain chain = harness.compile(componentNode("cancel-node", "cancel"));

        ExecutionResult result = harness.runtime().execute(
                chain,
                Map.of(),
                options(cancellation, Clock.fixed(RuntimeIrFixture.NOW, ZoneOffset.UTC), null, null)
        );

        assertEquals(ExecutionStatus.CANCELLED, result.status());
        assertEquals(ErrorCodes.RUNTIME_CANCELLED, result.error().code());
    }



    private static RuntimeFailure retryableFailure(String nodeId, String componentCode) {
        return new RuntimeFailure(new ExecutionError(
                ErrorCodes.COMPONENT_FAILED,
                "retryable component failure",
                nodeId,
                componentCode,
                ErrorCategory.COMPONENT,
                true,
                Map.of(),
                List.of()
        ));
    }

    private static void awaitCancellation(CancellationToken token, String nodeId) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (!token.isCancelled() && System.nanoTime() < deadline) {
            LockSupport.parkNanos(50_000);
        }
        if (!token.isCancelled()) {
            throw new IllegalStateException("timed out waiting for branch cancellation");
        }
        token.throwIfCancelled(nodeId);
    }

    private static void assertLatch(CountDownLatch latch) throws InterruptedException {
        if (!latch.await(2, TimeUnit.SECONDS)) {
            throw new IllegalStateException("timed out waiting for branch coordination");
        }
    }

    private record MalformedIr(String name, String json) {
    }

    private record CompilerCase(String name, String code, Executable compilation) {
    }
}
