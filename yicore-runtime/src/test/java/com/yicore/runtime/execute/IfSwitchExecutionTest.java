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
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.ir.ChainDefinition;
import com.yicore.runtime.ir.ExecutionLimits;
import com.yicore.runtime.ir.NodeDefinition;
import com.yicore.runtime.ir.NodeType;
import com.yicore.runtime.trace.TraceEventType;
import com.yicore.runtime.trace.TraceSink;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class IfSwitchExecutionTest {
    private static final Instant NOW = Instant.parse("2026-07-28T10:00:00Z");

    @Test
    void embeddedIfExecutesExactlySelectedBranchAndMissingElseIsNoOp() {
        AtomicInteger thenCalls = new AtomicInteger();
        AtomicInteger elseCalls = new AtomicInteger();
        MutableComponentRegistry components = registry(
                action("then", request -> {
                    thenCalls.incrementAndGet();
                    request.vars().set("output.selected", "then");
                    return VoidResult.INSTANCE;
                }),
                action("else", request -> {
                    elseCalls.incrementAndGet();
                    request.vars().set("output.selected", "else");
                    return VoidResult.INSTANCE;
                })
        );
        TreeChainRuntime runtime = runtime(components);
        CompiledChain trueChain = runtime.compile(definition(embeddedIf(
                "if", rule("$.input.ready", "EQ", true),
                componentNode("then-node", "then"), componentNode("else-node", "else"))));
        CompiledChain falseChain = runtime.compile(definition(embeddedIf(
                "if", rule("$.input.ready", "EQ", true), componentNode("then-node", "then"), null)));

        ExecutionResult selected = runtime.execute(trueChain, Map.of("ready", true), options());
        ExecutionResult noOp = runtime.execute(falseChain, Map.of("ready", false), options());

        assertEquals(Map.of("selected", "then"), selected.output());
        assertEquals(Map.of(), noOp.output());
        assertEquals(1, thenCalls.get());
        assertEquals(0, elseCalls.get());
        assertEquals(0, started(selected, "else-node"));
        assertEquals(0, started(noOp, "then-node"));
    }

    @Test
    void dynamicMatchesPatternSelectsThenBranch() {
        MutableComponentRegistry components = registry(
                writingAction("then", "then", new ArrayList<>()),
                writingAction("else", "else", new ArrayList<>())
        );
        TreeChainRuntime runtime = runtime(components);
        CompiledChain chain = runtime.compile(definition(embeddedIf(
                "if", pathRule("$.input.value", "MATCHES", "$.input.pattern"),
                componentNode("then-node", "then"), componentNode("else-node", "else"))));

        ExecutionResult result = runtime.execute(chain, Map.of("value", "yicore", "pattern", "yi(core)?"), options());

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(Map.of("selected", "then"), result.output());
        assertEquals(0, started(result, "else-node"));
    }

    @Test
    void decisionsEmitBranchExplanationWithoutRecordingSelectorValues() {
        var components = registry(action("then", request -> VoidResult.INSTANCE));
        var runtime = runtime(components);
        var ifChain = runtime.compile(definition(embeddedIf("if", rule("$.input.ready", "EQ", true),
                componentNode("then-node", "then"), null)));
        var ifResult = runtime.execute(ifChain, Map.of("ready", true), options());
        var ifDecision = ifResult.trace().stream()
                .filter(event -> event.type() == TraceEventType.DECISION_EVALUATED).findFirst().orElseThrow();

        assertEquals("IF", ifDecision.details().get("decisionType"));
        assertEquals(true, ifDecision.details().get("conditionResult"));
        assertEquals("THEN", ifDecision.details().get("selectedBranch"));

        var cases = new LinkedHashMap<String, NodeDefinition>();
        cases.put("private-runtime-value", componentNode("case-node", "then"));
        var switchChain = runtime.compile(definition(embeddedSwitch("switch",
                selector("PATH", "$.input.status"), cases, null)));
        var switchResult = runtime.execute(switchChain, Map.of("status", "private-runtime-value"), options());
        var switchDecision = switchResult.trace().stream()
                .filter(event -> event.type() == TraceEventType.DECISION_EVALUATED).findFirst().orElseThrow();

        assertEquals("SWITCH", switchDecision.details().get("decisionType"));
        assertEquals(0, switchDecision.details().get("selectedCaseIndex"));
        assertFalse(switchDecision.details().containsValue("private-runtime-value"));
    }

    @Test
    void invalidUnsupportedOrOversizedDynamicMatchesPatternFailsStably() {
        for (String pattern : List.of("[private", "(a)\\1", "(?<=a)b", "a".repeat(1_025))) {
            ExecutionResult result = executeDynamicMatches(Map.of("value", "aaaa", "pattern", pattern));

            assertConditionFailure(result);
            assertFalse(result.error().message().contains("private"));
            assertFalse(result.error().message().contains("PatternSyntaxException"));
            assertFalse(result.error().message().contains("RE2"));
        }
    }

    @Test
    void missingNullOrNonStringDynamicMatchesPatternFailsStably() {
        for (Map<String, Object> input : List.<Map<String, Object>>of(
                Map.of("value", "yicore"),
                nullableMap("value", "yicore", "pattern", null),
                Map.of("value", "yicore", "pattern", 7)
        )) {
            assertConditionFailure(executeDynamicMatches(input));
        }
    }

    @Test
    void oversizedDynamicMatchesInputFailsStably() {
        assertConditionFailure(executeDynamicMatches(Map.of(
                "value", "a".repeat(65_537), "pattern", "a+")));
    }

    @Test
    void adversarialMatchesInIfCompletesWithStableResultAndNoErrorEscapes() {
        TreeChainRuntime runtime = runtime(registry());
        CompiledChain chain = runtime.compile(definition(embeddedIf(
                "if", rule("$.input.value", "MATCHES", "(a|aa)+$"),
                new NodeDefinition("then", NodeType.THEN, null, List.of(), null, null, null, null,
                        Map.of(), null, null, null, List.of(), null, null, Map.of(), null, null, null, null,
                        null, null, null, Map.of(), Map.of(), null, null, null, null, Map.of(), null),
                null)));

        ExecutionResult result = assertDoesNotThrow(() -> runtime.execute(
                chain, Map.of("value", "a".repeat(5_000) + "!"), options()));

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(Map.of(), result.output());
    }

    @Test
    void embeddedConditionTypeMismatchUsesStableCurrentNodeFailure() {
        TreeChainRuntime runtime = runtime(registry());
        CompiledChain chain = runtime.compile(definition(embeddedIf(
                "if", rule("$.input.value", "GT", 1),
                new NodeDefinition("then", NodeType.THEN, null, List.of(), null, null, null, null,
                        Map.of(), null, null, null, List.of(), null, null, Map.of(), null, null, null, null,
                        null, null, null, Map.of(), Map.of(), null, null, null, null, Map.of(), null),
                null)));

        ExecutionResult result = runtime.execute(chain, Map.of("value", "private"), options());

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.RUNTIME_CONDITION, result.error().code());
        assertEquals("if", result.error().nodeId());
        assertEquals("Condition evaluation failed", result.error().message());
        assertFalse(result.error().message().contains("private"));
        assertFalse(result.error().message().contains("java.lang"));
    }

    @Test
    void falseEmbeddedIfExecutesOnlyElseAndPropagatesSelectedBranchFailure() {
        AtomicInteger thenCalls = new AtomicInteger();
        MutableComponentRegistry components = registry(
                action("then", request -> {
                    thenCalls.incrementAndGet();
                    request.vars().set("output.unselected", true);
                    return VoidResult.INSTANCE;
                }),
                action("fail", request -> {
                    request.vars().set("output.transient", true);
                    throw new IllegalStateException("private");
                })
        );
        TreeChainRuntime runtime = runtime(components);
        CompiledChain chain = runtime.compile(definition(embeddedIf(
                "if", rule("$.input.ready", "EQ", true),
                componentNode("then-node", "then"), componentNode("else-node", "fail"))));

        ExecutionResult result = runtime.execute(chain, Map.of("ready", false), options());

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.COMPONENT_FAILED, result.error().code());
        assertEquals("else-node", result.error().nodeId());
        assertEquals(Map.of(), result.output());
        assertEquals(0, thenCalls.get());
    }

    @Test
    void conditionComponentRequiresBooleanResultAndHasCoherentTrace() {
        AtomicInteger writes = new AtomicInteger();
        MutableComponentRegistry components = registry(
                component("condition", ComponentKind.CONDITION, request -> {
                    request.vars().set("output.conditionWrite", true);
                    return new BooleanResult(true);
                }),
                action("branch", request -> {
                    writes.incrementAndGet();
                    request.vars().set("output.branch", true);
                    return VoidResult.INSTANCE;
                })
        );
        TreeChainRuntime runtime = runtime(components);
        CompiledChain chain = runtime.compile(definition(componentIf(
                "if", componentNode("condition-node", "condition"), componentNode("branch-node", "branch"), null)));

        ExecutionResult result = runtime.execute(chain, Map.of(), options());

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(Map.of("conditionWrite", true, "branch", true), result.output());
        assertEquals(1, writes.get());
        for (String id : List.of("if", "condition-node", "branch-node")) {
            assertEquals(1, started(result, id));
            assertEquals(1, ended(result, id));
        }
    }

    @Test
    void wrongConditionResultFailsStablyWithoutCommittingComponentWritesOrStartingBranch() {
        AtomicInteger branchCalls = new AtomicInteger();
        MutableComponentRegistry components = registry(
                component("condition", ComponentKind.CONDITION, request -> {
                    request.vars().set("output.transient", true);
                    return new ValueResult(true);
                }),
                action("branch", request -> {
                    branchCalls.incrementAndGet();
                    return VoidResult.INSTANCE;
                })
        );
        TreeChainRuntime runtime = runtime(components);
        CompiledChain chain = runtime.compile(definition(componentIf(
                "if", componentNode("condition-node", "condition"), componentNode("branch-node", "branch"), null)));

        ExecutionResult result = runtime.execute(chain, Map.of(), options());

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.RUNTIME_CONDITION, result.error().code());
        assertEquals("condition-node", result.error().nodeId());
        assertEquals(Map.of(), result.output());
        assertEquals(0, branchCalls.get());
        assertEquals(0, started(result, "branch-node"));
    }

    @Test
    void switchUsesExactStringCaseDefaultOrNoOpAndPreservesOrder() {
        List<String> calls = new ArrayList<>();
        MutableComponentRegistry components = registry(
                writingAction("upper", "upper", calls),
                writingAction("lower", "lower", calls),
                writingAction("default", "default", calls)
        );
        LinkedHashMap<String, NodeDefinition> cases = new LinkedHashMap<>();
        cases.put("Premium", componentNode("upper-node", "upper"));
        cases.put("premium", componentNode("lower-node", "lower"));
        TreeChainRuntime runtime = runtime(components);
        CompiledChain withDefault = runtime.compile(definition(embeddedSwitch(
                "switch", selector("PATH", "$.input.tier"), cases, componentNode("default-node", "default"))));
        CompiledChain noDefault = runtime.compile(definition(embeddedSwitch(
                "switch", selector("LITERAL", "missing"), cases, null)));

        ExecutionResult exact = runtime.execute(withDefault, Map.of("tier", "premium"), options());
        ExecutionResult fallback = runtime.execute(withDefault, Map.of("tier", "missing"), options());
        ExecutionResult noOp = runtime.execute(noDefault, Map.of(), options());

        assertEquals(List.of("Premium", "premium"), List.copyOf(withDefault.root().cases().keySet()));
        assertEquals(Map.of("selected", "lower"), exact.output());
        assertEquals(Map.of("selected", "default"), fallback.output());
        assertEquals(Map.of(), noOp.output());
        assertEquals(List.of("lower", "default"), calls);
        assertEquals(0, started(exact, "upper-node"));
        assertEquals(0, started(exact, "default-node"));
    }

    @Test
    void switchPreservesExactWhitespaceAndCaseAcrossLiteralPathAndComponentSelectors() {
        List<String> calls = new ArrayList<>();
        MutableComponentRegistry components = registry(
                writingAction("plain", "plain", calls),
                writingAction("spaced", "spaced", calls),
                component("selector", ComponentKind.SWITCH, request -> new SwitchResult(" A "))
        );
        LinkedHashMap<String, NodeDefinition> cases = new LinkedHashMap<>();
        cases.put("A", componentNode("plain-node", "plain"));
        cases.put(" A ", componentNode("spaced-node", "spaced"));
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult literal = runtime.execute(runtime.compile(definition(embeddedSwitch(
                "literal-switch", selector("LITERAL", " A "), cases, null))), Map.of(), options());
        ExecutionResult path = runtime.execute(runtime.compile(definition(embeddedSwitch(
                "path-switch", selector("PATH", "$.input.tier"), cases, null))),
                Map.of("tier", " A "), options());
        ExecutionResult component = runtime.execute(runtime.compile(definition(componentSwitch(
                "component-switch", componentNode("selector-node", "selector"), cases, null))),
                Map.of(), options());

        assertEquals(Map.of("selected", "spaced"), literal.output());
        assertEquals(Map.of("selected", "spaced"), path.output());
        assertEquals(Map.of("selected", "spaced"), component.output());
        assertEquals(List.of("spaced", "spaced", "spaced"), calls);
    }

    @Test
    void unsafeSwitchPathCannotReachRuntimeJsonPathExecution() {
        for (String path : List.of(
                "$.input.items[?(@.name =~ /(a|aa)+$/)]",
                "$.input..name",
                "$.input.*",
                "$.input.items[(@.length-1)]",
                "$.input.items[0:1]"
        )) {
            TreeChainRuntime runtime = runtime(registry());
            RuntimeException failure = assertThrows(RuntimeException.class, () -> runtime.compile(definition(
                    embeddedSwitch("switch", selector("PATH", path),
                            Map.of("A", new NodeDefinition("a", NodeType.THEN, null, List.of(), null, null,
                                    null, null, Map.of(), null, null, null, List.of(), null, null, Map.of(),
                                    null, null, null, null, null, null, null, Map.of(), Map.of(),
                                    null, null, null, null, Map.of(), null)), null))));
            assertFalse(failure.getMessage().contains("java."));
        }
    }

    @Test
    void switchSelectorComponentRequiresSwitchResultAndUsesCoherentTrace() {
        MutableComponentRegistry components = registry(
                component("selector", ComponentKind.SWITCH, request -> {
                    request.vars().set("output.selectorWrite", true);
                    return new SwitchResult("A");
                }),
                writingAction("case", "case", new ArrayList<>())
        );
        TreeChainRuntime runtime = runtime(components);
        CompiledChain chain = runtime.compile(definition(componentSwitch(
                "switch", componentNode("selector-node", "selector"),
                Map.of("A", componentNode("case-node", "case")), null)));

        ExecutionResult result = runtime.execute(chain, Map.of(), options());

        assertEquals(Map.of("selectorWrite", true, "selected", "case"), result.output());
        for (String id : List.of("switch", "selector-node", "case-node")) {
            assertEquals(1, started(result, id));
            assertEquals(1, ended(result, id));
        }
    }

    @Test
    void wrongSwitchResultFailsAsComponentFailureWithoutWritesOrSelectedCase() {
        AtomicInteger caseCalls = new AtomicInteger();
        MutableComponentRegistry components = registry(
                component("selector", ComponentKind.SWITCH, request -> {
                    request.vars().set("output.transient", true);
                    return new BooleanResult(true);
                }),
                action("case", request -> {
                    caseCalls.incrementAndGet();
                    return VoidResult.INSTANCE;
                })
        );
        TreeChainRuntime runtime = runtime(components);
        CompiledChain chain = runtime.compile(definition(componentSwitch(
                "switch", componentNode("selector-node", "selector"),
                Map.of("A", componentNode("case-node", "case")), null)));

        ExecutionResult result = runtime.execute(chain, Map.of(), options());

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.COMPONENT_FAILED, result.error().code());
        assertEquals("selector-node", result.error().nodeId());
        assertEquals(Map.of(), result.output());
        assertEquals(0, caseCalls.get());
        assertEquals(0, started(result, "case-node"));
    }

    @Test
    void cancellationDeadlineAndNodeBudgetStopBeforeConditionOrBranchStarts() {
        AtomicInteger conditionCalls = new AtomicInteger();
        AtomicInteger branchCalls = new AtomicInteger();
        MutableComponentRegistry components = registry(
                component("condition", ComponentKind.CONDITION, request -> {
                    conditionCalls.incrementAndGet();
                    return new BooleanResult(true);
                }),
                action("branch", request -> {
                    branchCalls.incrementAndGet();
                    return VoidResult.INSTANCE;
                })
        );
        TreeChainRuntime runtime = runtime(components);
        CompiledChain compiled = runtime.compile(definition(componentIf(
                "if", componentNode("condition-node", "condition"), componentNode("branch-node", "branch"), null)));

        CancellationSource cancelled = new CancellationSource();
        cancelled.cancel("stop");
        ExecutionResult beforeCondition = runtime.execute(compiled, Map.of(), options(cancelled, fixedClock(), null));

        ExecutionLimits oneNode = new ExecutionLimits(30_000, 100, 1, 10, 1, 1_000_000);
        ExecutionResult conditionBudget = runtime.execute(compiled, Map.of(), options(new CancellationSource(),
                fixedClock(), oneNode));

        ExecutionLimits twoNodes = new ExecutionLimits(30_000, 100, 1, 10, 2, 1_000_000);
        ExecutionResult branchBudget = runtime.execute(compiled, Map.of(), options(new CancellationSource(),
                fixedClock(), twoNodes));

        CompiledChain deadlineChain = new CompiledChain(
                compiled.code(), compiled.name(), compiled.version(), compiled.root(), compiled.variables(),
                new ExecutionLimits(1, 100, 1, 10, 10, 1_000_000), compiled.semanticHash());
        ExecutionResult deadline = runtime.execute(deadlineChain, Map.of(), options(new CancellationSource(),
                new AdvancingClock(NOW, 3), null));

        assertEquals(ErrorCodes.RUNTIME_CANCELLED, beforeCondition.error().code());
        assertEquals(ErrorCodes.RUNTIME_NODE_LIMIT, conditionBudget.error().code());
        assertEquals("condition-node", conditionBudget.error().nodeId());
        assertEquals(ErrorCodes.RUNTIME_NODE_LIMIT, branchBudget.error().code());
        assertEquals("branch-node", branchBudget.error().nodeId());
        assertEquals(ErrorCodes.RUNTIME_TIMEOUT, deadline.error().code());
        assertEquals(1, conditionCalls.get());
        assertEquals(0, branchCalls.get());
        assertEquals(0, started(conditionBudget, "condition-node"));
        assertEquals(0, started(branchBudget, "branch-node"));
    }

    private static RuntimeComponent writingAction(String code, String value, List<String> calls) {
        return action(code, request -> {
            calls.add(value);
            request.vars().set("output.selected", value);
            return VoidResult.INSTANCE;
        });
    }

    private static RuntimeComponent action(String code, Execution execution) {
        return component(code, ComponentKind.ACTION, execution);
    }

    private static RuntimeComponent component(String code, ComponentKind kind, Execution execution) {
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
                return new ComponentContract(Set.of(), Set.of("output.selected", "output.transient",
                        "output.conditionWrite", "output.selectorWrite", "output.branch", "output.unselected"),
                        Map.of());
            }

            @Override
            public ComponentResult execute(ComponentRequest request) throws Exception {
                return execution.execute(request);
            }
        };
    }

    private static TreeChainRuntime runtime(MutableComponentRegistry components) {
        return new TreeChainRuntime(
                new DefaultRuntimeCompiler(components, (code, version) -> null), components, () -> "execution-1");
    }

    private static MutableComponentRegistry registry(RuntimeComponent... components) {
        MutableComponentRegistry registry = new MutableComponentRegistry();
        for (RuntimeComponent component : components) {
            registry.register(component);
        }
        return registry;
    }

    private static ChainDefinition definition(NodeDefinition root) {
        return new ChainDefinition("chain", "Chain", "1", root, List.of());
    }

    private static NodeDefinition componentNode(String id, String code) {
        return new NodeDefinition(id, NodeType.COMPONENT, null, List.of(), null, null, null, null,
                Map.of(), null, null, null, List.of(), null, code, Map.of(), null, null, null, null,
                null, null, null, Map.of(), Map.of(), null, null, null, null, Map.of(), null);
    }

    private static NodeDefinition embeddedIf(
            String id,
            Object expression,
            NodeDefinition thenBranch,
            NodeDefinition elseBranch
    ) {
        return rawIf(id, null, Map.of("conditionExpression", expression), thenBranch, elseBranch);
    }

    private static NodeDefinition componentIf(
            String id,
            NodeDefinition condition,
            NodeDefinition thenBranch,
            NodeDefinition elseBranch
    ) {
        return rawIf(id, condition, Map.of(), thenBranch, elseBranch);
    }

    private static NodeDefinition rawIf(
            String id,
            NodeDefinition condition,
            Map<String, Object> config,
            NodeDefinition thenBranch,
            NodeDefinition elseBranch
    ) {
        return new NodeDefinition(id, NodeType.IF, null, List.of(), null, condition, thenBranch, elseBranch,
                Map.of(), null, null, null, List.of(), null, null, config, null, null, null, null,
                null, null, null, Map.of(), Map.of(), null, null, null, null, Map.of(), null);
    }

    private static NodeDefinition embeddedSwitch(
            String id,
            Object selector,
            Map<String, NodeDefinition> cases,
            NodeDefinition defaultCase
    ) {
        return rawSwitch(id, null, Map.of("selector", selector), cases, defaultCase);
    }

    private static NodeDefinition componentSwitch(
            String id,
            NodeDefinition selector,
            Map<String, NodeDefinition> cases,
            NodeDefinition defaultCase
    ) {
        return rawSwitch(id, selector, Map.of(), cases, defaultCase);
    }

    private static NodeDefinition rawSwitch(
            String id,
            NodeDefinition selector,
            Map<String, Object> config,
            Map<String, NodeDefinition> cases,
            NodeDefinition defaultCase
    ) {
        return new NodeDefinition(id, NodeType.SWITCH, null, List.of(), null, selector, null, null,
                cases, defaultCase, null, null, List.of(), null, null, config, null, null, null, null,
                null, null, null, Map.of(), Map.of(), null, null, null, null, Map.of(), null);
    }

    private static Map<String, Object> rule(String path, String operator, Object value) {
        return Map.of("logic", "RULE", "rule", Map.of(
                "leftPath", path, "operator", operator, "rightLiteral", value));
    }

    private static Map<String, Object> pathRule(String path, String operator, String rightPath) {
        return Map.of("logic", "RULE", "rule", Map.of(
                "leftPath", path, "operator", operator, "rightPath", rightPath));
    }

    private static ExecutionResult executeDynamicMatches(Map<String, Object> input) {
        TreeChainRuntime runtime = runtime(registry());
        CompiledChain chain = runtime.compile(definition(embeddedIf(
                "if", pathRule("$.input.value", "MATCHES", "$.input.pattern"),
                new NodeDefinition("then", NodeType.THEN, null, List.of(), null, null, null, null,
                        Map.of(), null, null, null, List.of(), null, null, Map.of(), null, null, null, null,
                        null, null, null, Map.of(), Map.of(), null, null, null, null, Map.of(), null),
                null)));
        return runtime.execute(chain, input, options());
    }

    private static void assertConditionFailure(ExecutionResult result) {
        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.RUNTIME_CONDITION, result.error().code());
        assertEquals("if", result.error().nodeId());
        assertEquals("Condition evaluation failed", result.error().message());
    }

    private static Map<String, Object> nullableMap(String firstKey, Object firstValue,
                                                   String secondKey, Object secondValue) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put(firstKey, firstValue);
        result.put(secondKey, secondValue);
        return result;
    }

    private static Map<String, Object> selector(String kind, String value) {
        return Map.of("kind", kind, "value", value);
    }

    private static ExecutionOptions options() {
        return options(new CancellationSource(), fixedClock(), null);
    }

    private static ExecutionOptions options(CancellationSource cancellation, Clock clock, ExecutionLimits limits) {
        return new ExecutionOptions(null, TraceSink.noop(), cancellation, clock, null, limits);
    }

    private static Clock fixedClock() {
        return Clock.fixed(NOW, ZoneOffset.UTC);
    }

    private static long started(ExecutionResult result, String nodeId) {
        return result.trace().stream().filter(event -> event.type() == TraceEventType.NODE_STARTED)
                .filter(event -> nodeId.equals(event.nodeId())).count();
    }

    private static long ended(ExecutionResult result, String nodeId) {
        return result.trace().stream().filter(event -> event.type() == TraceEventType.NODE_SUCCEEDED)
                .filter(event -> nodeId.equals(event.nodeId())).count();
    }

    @FunctionalInterface
    private interface Execution {
        ComponentResult execute(ComponentRequest request) throws Exception;
    }

    private static final class AdvancingClock extends Clock {
        private final Instant base;
        private final int expireAtCall;
        private final AtomicInteger calls = new AtomicInteger();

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
}
