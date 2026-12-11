/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.compile.DefaultRuntimeCompiler;
import com.yicore.runtime.component.ComponentContract;
import com.yicore.runtime.component.ComponentKind;
import com.yicore.runtime.component.ComponentRequest;
import com.yicore.runtime.component.ComponentResult;
import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.component.RuntimeComponent;
import com.yicore.runtime.component.ValueResult;
import com.yicore.runtime.component.VoidResult;
import com.yicore.runtime.context.ContextMergeStrategyRegistry;
import com.yicore.runtime.ir.ChainDefinition;
import com.yicore.runtime.ir.ExecutionLimits;
import com.yicore.runtime.ir.IrDocument;
import com.yicore.runtime.ir.MergePolicy;
import com.yicore.runtime.ir.NodeDefinition;
import com.yicore.runtime.ir.NodeType;
import com.yicore.runtime.ir.UiMetadata;
import com.yicore.runtime.ir.VariableDefinition;
import com.yicore.runtime.ir.VariableDirection;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;

class VariableDefaultIsolationTest {

    @Test
    void isolatesNestedDefaultsAcrossRunsAfterComponentsMutateWritableLeaves() {
        Fixture fixture = fixture();

        ExecutionResult first = fixture.runtime().execute(
                fixture.chain(), Map.of(), ExecutionOptions.defaults());
        ExecutionResult second = fixture.runtime().execute(
                fixture.chain(), Map.of(), ExecutionOptions.defaults());

        assertEquals(ExecutionStatus.SUCCEEDED, first.status());
        assertEquals(inputDefault(), first.output().get("capturedInput"));
        assertEquals(localDefault(), first.output().get("capturedLocal"));
        assertEquals(outputDefault(), first.output().get("capturedOutput"));
        assertEquals(List.of(Map.of("source", "mutated-output")), first.output().get("outputDefault"));
        assertEquals(inputDefault(), second.output().get("capturedInput"));
        assertEquals(localDefault(), second.output().get("capturedLocal"));
        assertEquals(outputDefault(), second.output().get("capturedOutput"));
        assertEquals(List.of(Map.of("source", "mutated-output")), second.output().get("outputDefault"));
        assertNotSame(first.output().get("capturedInput"), second.output().get("capturedInput"));
        assertNotSame(first.output().get("capturedLocal"), second.output().get("capturedLocal"));
        assertNotSame(first.output().get("capturedOutput"), second.output().get("capturedOutput"));
        assertNotSame(defaultValue(fixture.chain(), "input.inputDefault"), first.output().get("capturedInput"));
        assertNotSame(defaultValue(fixture.chain(), "vars.localDefault"), first.output().get("capturedLocal"));
        assertNotSame(defaultValue(fixture.chain(), "output.outputDefault"), first.output().get("capturedOutput"));
        assertEquals(inputDefault(), defaultValue(fixture.chain(), "input.inputDefault"));
        assertEquals(localDefault(), defaultValue(fixture.chain(), "vars.localDefault"));
        assertEquals(outputDefault(), defaultValue(fixture.chain(), "output.outputDefault"));
    }

    @Test
    void callerInputOverridesTheDeclaredInputDefaultWithoutAliasing() {
        Fixture fixture = fixture();
        Map<String, Object> callerValue = new LinkedHashMap<>(Map.of(
                "nested", new LinkedHashMap<>(Map.of("items", new java.util.ArrayList<>(List.of("caller"))))));

        ExecutionResult result = fixture.runtime().execute(
                fixture.chain(), Map.of("inputDefault", callerValue), ExecutionOptions.defaults());
        ((List<Object>) ((Map<String, Object>) callerValue.get("nested")).get("items")).set(0, "late");

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(Map.of("nested", Map.of("items", List.of("caller"))), result.output().get("capturedInput"));
        assertNotSame(callerValue, result.output().get("capturedInput"));
    }

    @Test
    void fillsMissingNestedInputDefaultWithoutReplacingCallerObject() {
        Fixture fixture = profileFixture(new VariableDefinition(
                "input.profile.locale", "string", VariableDirection.INPUT, false, "zh-CN",
                MergePolicy.REJECT, null, null
        ));

        ExecutionResult result = fixture.runtime().execute(
                fixture.chain(), Map.of("profile", Map.of("name", "Alice")), ExecutionOptions.defaults());

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(Map.of("name", "Alice", "locale", "zh-CN"), result.output().get("profile"));
    }

    @Test
    void doesNotDeepMergeCallerInputWhenTheDeclaredInputPathAlreadyExists() {
        Fixture fixture = profileFixture(new VariableDefinition(
                "input.profile", "json", VariableDirection.INPUT, false, Map.of("locale", "zh-CN"),
                MergePolicy.REJECT, null, null
        ));

        ExecutionResult result = fixture.runtime().execute(
                fixture.chain(), Map.of("profile", Map.of("name", "Alice")), ExecutionOptions.defaults());

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(Map.of("name", "Alice"), result.output().get("profile"));
    }

    @Test
    void overlappingDefaultsAreOrderIndependentAcrossInputLocalAndOutput() {
        List<VariableDefinition> parentThenChild = overlappingDefinitions(true, true, true);
        List<VariableDefinition> childThenParent = overlappingDefinitions(false, false, false);
        Fixture firstFixture = overlapFixture(parentThenChild);
        Fixture reverseFixture = overlapFixture(childThenParent);

        ExecutionResult first = firstFixture.runtime().execute(
                firstFixture.chain(), Map.of(), ExecutionOptions.defaults());
        ExecutionResult second = reverseFixture.runtime().execute(
                reverseFixture.chain(), Map.of(), ExecutionOptions.defaults());

        Map<String, Object> expected = Map.of("name", "default", "locale", "zh-CN");
        assertEquals(ExecutionStatus.SUCCEEDED, first.status());
        assertEquals(expected, first.output().get("capturedInput"));
        assertEquals(expected, first.output().get("capturedLocal"));
        assertEquals(expected, first.output().get("capturedOutput"));
        assertEquals(expected, second.output().get("capturedInput"));
        assertEquals(expected, second.output().get("capturedLocal"));
        assertEquals(expected, second.output().get("capturedOutput"));
    }

    @Test
    void scalarParentDefaultsYieldToChildDefaultsAcrossDirectionsAndDeclarationOrders() {
        Fixture parentFirstFixture = overlapFixture(scalarOverlappingDefinitions(true));
        Fixture childFirstFixture = overlapFixture(scalarOverlappingDefinitions(false));

        ExecutionResult parentFirst = parentFirstFixture.runtime().execute(
                parentFirstFixture.chain(), Map.of(), ExecutionOptions.defaults());
        ExecutionResult childFirst = childFirstFixture.runtime().execute(
                childFirstFixture.chain(), Map.of(), ExecutionOptions.defaults());

        Map<String, Object> expected = Map.of("locale", "zh-CN");
        assertEquals(ExecutionStatus.SUCCEEDED, parentFirst.status());
        assertEquals(expected, parentFirst.output().get("capturedInput"));
        assertEquals(expected, parentFirst.output().get("capturedLocal"));
        assertEquals(expected, parentFirst.output().get("capturedOutput"));
        assertEquals(ExecutionStatus.SUCCEEDED, childFirst.status());
        assertEquals(expected, childFirst.output().get("capturedInput"));
        assertEquals(expected, childFirst.output().get("capturedLocal"));
        assertEquals(expected, childFirst.output().get("capturedOutput"));
    }

    @Test
    void childDefaultReplacesScalarPrefixInsideParentMapDefault() {
        Fixture fixture = overlapFixture(List.of(
                profileDefinition("input.profile", VariableDirection.INPUT,
                        Map.of("name", "default", "preferences", "base")),
                profileDefinition("input.profile.preferences.locale", VariableDirection.INPUT, "zh-CN")
        ));

        ExecutionResult result = fixture.runtime().execute(
                fixture.chain(), Map.of(), ExecutionOptions.defaults());

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(
                Map.of("name", "default", "preferences", Map.of("locale", "zh-CN")),
                result.output().get("capturedInput")
        );
    }

    @Test
    void declaredParentCallerInputSuppressesDescendantDefault() {
        Fixture fixture = overlapFixture(overlappingDefinitions(true, false, false));

        ExecutionResult result = fixture.runtime().execute(
                fixture.chain(), Map.of("profile", Map.of("name", "Alice")), ExecutionOptions.defaults());

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(Map.of("name", "Alice"), result.output().get("capturedInput"));
    }

    @Test
    void undeclaredCallerContainerReceivesMissingLeafDefault() {
        Fixture fixture = overlapFixture(List.of(inputChildDefinition()));

        ExecutionResult result = fixture.runtime().execute(
                fixture.chain(), Map.of("profile", Map.of("name", "Alice")), ExecutionOptions.defaults());

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(Map.of("name", "Alice", "locale", "zh-CN"), result.output().get("capturedInput"));
    }

    @Test
    void explicitNullAndScalarCallerPrefixesSuppressDescendantDefaults() {
        Fixture fixture = overlapFixture(List.of(inputChildDefinition()));

        ExecutionResult nullResult = fixture.runtime().execute(
                fixture.chain(), java.util.Collections.singletonMap("profile", null), ExecutionOptions.defaults());
        ExecutionResult scalarResult = fixture.runtime().execute(
                fixture.chain(), Map.of("profile", "provided"), ExecutionOptions.defaults());

        assertEquals(ExecutionStatus.SUCCEEDED, nullResult.status());
        assertEquals(null, nullResult.output().get("capturedInput"));
        assertEquals(ExecutionStatus.SUCCEEDED, scalarResult.status());
        assertEquals("provided", scalarResult.output().get("capturedInput"));
    }

    @Test
    void listParentDefaultsYieldToIndexedChildDefaultsAcrossDirectionsAndDeclarationOrders() {
        Fixture parentFirstFixture = listFixture(listOverlappingDefinitions(true));
        Fixture childFirstFixture = listFixture(listOverlappingDefinitions(false));

        ExecutionResult parentFirst = parentFirstFixture.runtime().execute(
                parentFirstFixture.chain(), Map.of(), ExecutionOptions.defaults());
        ExecutionResult childFirst = childFirstFixture.runtime().execute(
                childFirstFixture.chain(), Map.of(), ExecutionOptions.defaults());

        List<Object> expected = List.of(Map.of("name", "x"));
        assertCapturedItems(parentFirst, expected);
        assertCapturedItems(childFirst, expected);
    }

    @Test
    void indexedChildDefaultCreatesFirstElementForMissingAndEmptyCallerLists() {
        Fixture fixture = listFixture(List.of(itemChildDefinition("input", VariableDirection.INPUT)));

        ExecutionResult missing = fixture.runtime().execute(
                fixture.chain(), Map.of(), ExecutionOptions.defaults());
        ExecutionResult empty = fixture.runtime().execute(
                fixture.chain(), Map.of("items", List.of()), ExecutionOptions.defaults());

        assertEquals(ExecutionStatus.SUCCEEDED, missing.status());
        assertEquals(List.of(Map.of("name", "x")), missing.output().get("capturedInput"));
        assertEquals(ExecutionStatus.SUCCEEDED, empty.status());
        assertEquals(List.of(Map.of("name", "x")), empty.output().get("capturedInput"));
    }

    @Test
    void indexedChildDefaultExtendsShortCallerListWithNullPlaceholders() {
        Fixture fixture = listFixture(List.of(profileDefinition(
                "input.items.2.name", VariableDirection.INPUT, "x")));

        ExecutionResult result = fixture.runtime().execute(
                fixture.chain(), Map.of("items", List.of(Map.of("existing", true))), ExecutionOptions.defaults());

        List<Object> expected = new java.util.ArrayList<>(java.util.Arrays.asList(
                Map.of("existing", true), null, Map.of("name", "x")));
        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(expected, result.output().get("capturedInput"));
    }

    @Test
    void indexedChildDefaultFillsMissingFieldInCallerMapElement() {
        Fixture fixture = listFixture(List.of(itemChildDefinition("input", VariableDirection.INPUT)));

        ExecutionResult result = fixture.runtime().execute(
                fixture.chain(), Map.of("items", List.of(Map.of("existing", true))), ExecutionOptions.defaults());

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(
                List.of(Map.of("existing", true, "name", "x")),
                result.output().get("capturedInput")
        );
    }

    @Test
    void indexedChildDefaultDoesNotReplaceCallerScalarOrNullElements() {
        Fixture fixture = listFixture(List.of(itemChildDefinition("input", VariableDirection.INPUT)));

        ExecutionResult scalar = fixture.runtime().execute(
                fixture.chain(), Map.of("items", List.of("caller")), ExecutionOptions.defaults());
        ExecutionResult explicitNull = fixture.runtime().execute(
                fixture.chain(), Map.of("items", java.util.Collections.singletonList(null)),
                ExecutionOptions.defaults());

        assertEquals(ExecutionStatus.SUCCEEDED, scalar.status());
        assertEquals(List.of("caller"), scalar.output().get("capturedInput"));
        assertEquals(ExecutionStatus.SUCCEEDED, explicitNull.status());
        assertEquals(java.util.Collections.singletonList(null), explicitNull.output().get("capturedInput"));
    }

    @Test
    void indexedChildDefaultsReplaceScalarParentsWithListsAcrossDirections() {
        Fixture fixture = listFixture(scalarListOverlappingDefinitions());

        ExecutionResult result = fixture.runtime().execute(
                fixture.chain(), Map.of(), ExecutionOptions.defaults());

        assertCapturedItems(result, List.of(Map.of("name", "x")));
    }

    @Test
    void indexedChildDefaultsReplaceInternalScalarsWithListsAcrossDirections() {
        Fixture fixture = listFixture(internalScalarListOverlappingDefinitions());

        ExecutionResult result = fixture.runtime().execute(
                fixture.chain(), Map.of(), ExecutionOptions.defaults());

        assertCapturedItems(result, Map.of("nested", List.of(Map.of("name", "x"))));
    }

    @Test
    void mapParentDefaultsYieldToIndexedChildDefaultsAcrossDirectionsAndDeclarationOrders() {
        Fixture parentFirstFixture = listFixture(mapToListOverlappingDefinitions(true));
        Fixture childFirstFixture = listFixture(mapToListOverlappingDefinitions(false));

        ExecutionResult parentFirst = parentFirstFixture.runtime().execute(
                parentFirstFixture.chain(), Map.of(), ExecutionOptions.defaults());
        ExecutionResult childFirst = childFirstFixture.runtime().execute(
                childFirstFixture.chain(), Map.of(), ExecutionOptions.defaults());

        List<Object> expected = List.of(Map.of("name", "x"));
        assertCapturedItems(parentFirst, expected);
        assertCapturedItems(childFirst, expected);
    }

    @Test
    void listParentDefaultsYieldToNamedChildDefaultsAcrossDirectionsAndDeclarationOrders() {
        Fixture parentFirstFixture = overlapFixture(listToMapOverlappingDefinitions(true));
        Fixture childFirstFixture = overlapFixture(listToMapOverlappingDefinitions(false));

        ExecutionResult parentFirst = parentFirstFixture.runtime().execute(
                parentFirstFixture.chain(), Map.of(), ExecutionOptions.defaults());
        ExecutionResult childFirst = childFirstFixture.runtime().execute(
                childFirstFixture.chain(), Map.of(), ExecutionOptions.defaults());

        Map<String, Object> expected = Map.of("name", "x");
        assertCapturedProfiles(parentFirst, expected);
        assertCapturedProfiles(childFirst, expected);
    }

    @Test
    void rootNumericKeysRemainInsideMapNamespacesAcrossDirections() {
        Fixture fixture = overlapFixture(List.of(
                profileDefinition("input.0.name", VariableDirection.INPUT, "x"),
                profileDefinition("vars.0.name", VariableDirection.LOCAL, "x"),
                profileDefinition("output.0.name", VariableDirection.OUTPUT, "x")
        ), "0");

        ExecutionResult result = fixture.runtime().execute(
                fixture.chain(), Map.of(), ExecutionOptions.defaults());

        assertCapturedProfiles(result, Map.of("name", "x"));
    }

    @Test
    void incompatibleUndeclaredCallerContainersSuppressDescendantDefaults() {
        Fixture indexedChildFixture = listFixture(List.of(
                itemChildDefinition("input", VariableDirection.INPUT)));
        Fixture namedChildFixture = overlapFixture(List.of(
                profileDefinition("input.profile.name", VariableDirection.INPUT, "x")));

        Map<String, Object> callerMap = Map.of("kept", true);
        List<Object> callerList = List.of("kept");
        ExecutionResult mapResult = indexedChildFixture.runtime().execute(
                indexedChildFixture.chain(), Map.of("items", callerMap), ExecutionOptions.defaults());
        ExecutionResult listResult = namedChildFixture.runtime().execute(
                namedChildFixture.chain(), Map.of("profile", callerList), ExecutionOptions.defaults());

        assertEquals(ExecutionStatus.SUCCEEDED, mapResult.status());
        assertEquals(callerMap, mapResult.output().get("capturedInput"));
        assertEquals(ExecutionStatus.SUCCEEDED, listResult.status());
        assertEquals(callerList, listResult.output().get("capturedInput"));
    }

    @Test
    void rejectsUnmaterializableCompiledDefaultBeforeTheFirstComponentRuns() {
        AtomicInteger calls = new AtomicInteger();
        MutableComponentRegistry components = new MutableComponentRegistry();
        components.register(new CountingComponent(calls));
        DefaultRuntimeCompiler compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        CompiledChain base = compiler.compile(new IrDocument(
                "1.1",
                new ChainDefinition("runtime-default-limit", "Runtime default limit", "1",
                        componentNode("count", "counting"), List.of()),
                ExecutionLimits.defaults(),
                UiMetadata.empty()
        ));
        CompiledChain invalid = new CompiledChain(
                base.code(), base.name(), base.version(), base.root(), List.of(new VariableDefinition(
                "vars.items." + ExecutionLimits.hardMax().maxIterations() + ".name",
                "string", VariableDirection.LOCAL, false, "value", MergePolicy.REJECT, null, null)),
                base.limits(), base.semanticHash()
        );

        ExecutionResult result = new TreeChainRuntime(compiler, components, () -> "runtime-default-limit").execute(
                invalid, Map.of(), ExecutionOptions.defaults());

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(0, calls.get());

        CompiledChain tooDeep = withVariable(base, new VariableDefinition(
                deepPath(ExecutionLimits.hardMax().maxDepth() + 1),
                "string", VariableDirection.LOCAL, false, "value", MergePolicy.REJECT, null, null));
        ExecutionResult deepResult = new TreeChainRuntime(
                compiler, components, () -> "runtime-default-depth-limit"
        ).execute(tooDeep, Map.of(), ExecutionOptions.defaults());

        assertEquals(ExecutionStatus.FAILED, deepResult.status());
        assertEquals(0, calls.get());
    }

    @Test
    void unmaterializedCompiledPathsDoNotPreventTheFirstComponentFromRunning() {
        AtomicInteger calls = new AtomicInteger();
        MutableComponentRegistry components = new MutableComponentRegistry();
        components.register(new CountingComponent(calls));
        DefaultRuntimeCompiler compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        CompiledChain base = compiler.compile(new IrDocument(
                "1.1",
                new ChainDefinition("runtime-empty-default", "Runtime empty default", "1",
                        componentNode("count", "counting"), List.of()),
                ExecutionLimits.defaults(),
                UiMetadata.empty()
        ));
        List<VariableDefinition> variables = List.of(
                new VariableDefinition(
                        "vars.items." + ExecutionLimits.hardMax().maxIterations() + ".name",
                        "string", VariableDirection.LOCAL, false, null, MergePolicy.REJECT, null, null),
                new VariableDefinition(
                        deepPath(ExecutionLimits.hardMax().maxDepth() + 1),
                        "string", VariableDirection.LOCAL, false, null, MergePolicy.REJECT, null, null)
        );
        CompiledChain unmaterialized = new CompiledChain(
                base.code(), base.name(), base.version(), base.root(), variables,
                base.limits(), base.semanticHash()
        );

        ExecutionResult result = new TreeChainRuntime(
                compiler, components, () -> "runtime-empty-default"
        ).execute(unmaterialized, Map.of(), ExecutionOptions.defaults());

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(1, calls.get());
    }

    @Test
    void numericSegmentsAdjacentToNamespacesRemainMapKeys() {
        String key = "2147483647";
        Fixture fixture = overlapFixture(List.of(
                profileDefinition("input." + key, VariableDirection.INPUT, "input-value"),
                profileDefinition("vars." + key, VariableDirection.LOCAL, "local-value"),
                profileDefinition("output." + key, VariableDirection.OUTPUT, "output-value")
        ), key);

        ExecutionResult result = fixture.runtime().execute(
                fixture.chain(), Map.of(), ExecutionOptions.defaults());

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals("input-value", result.output().get("capturedInput"));
        assertEquals("local-value", result.output().get("capturedLocal"));
        assertEquals("output-value", result.output().get("capturedOutput"));
    }

    @Test
    void compilerAndRuntimeUseTheSameRegistryToInvokeCustomMergeStrategy() {
        AtomicInteger calls = new AtomicInteger();
        ContextMergeStrategyRegistry strategies = ContextMergeStrategyRegistry.of(Map.of(
                "sum", (path, values) -> {
                    calls.incrementAndGet();
                    return values.stream().mapToInt(value -> ((Number) value.value()).intValue()).sum();
                }
        ));
        MutableComponentRegistry components = new MutableComponentRegistry();
        components.register(new OutputComponent("first", 1));
        components.register(new OutputComponent("second", 2));
        DefaultRuntimeCompiler compiler = new DefaultRuntimeCompiler(components, (code, version) -> null, strategies);
        CompiledChain chain = compiler.compile(new IrDocument(
                "1.1",
                new ChainDefinition("custom-merge", "Custom merge", "1", whenNode(), List.of(
                        new VariableDefinition("output.value", "number", VariableDirection.OUTPUT, false, null,
                                MergePolicy.CUSTOM, "sum", null)
                )),
                ExecutionLimits.defaults(),
                UiMetadata.empty()
        ));
        TreeChainRuntime runtime = new TreeChainRuntime(compiler, components, null, () -> "custom-merge", strategies);

        ExecutionResult result = runtime.execute(chain, Map.of(), ExecutionOptions.defaults());

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(3, result.output().get("value"));
        assertEquals(1, calls.get());
    }

    private static Fixture fixture() {
        MutableComponentRegistry components = new MutableComponentRegistry();
        components.register(new CaptureDefaultsComponent());
        DefaultRuntimeCompiler compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        List<VariableDefinition> variables = List.of(
                variable("input.inputDefault", VariableDirection.INPUT, "input-default"),
                variable("output.outputDefault", VariableDirection.OUTPUT, "output-default"),
                variable("vars.localDefault", VariableDirection.LOCAL, "local-default")
        );
        IrDocument document = new IrDocument(
                "1.1",
                new ChainDefinition("defaults", "Defaults", "1", captureNode(), variables),
                ExecutionLimits.defaults(),
                UiMetadata.empty()
        );
        CompiledChain chain = compiler.compile(document);
        return new Fixture(new TreeChainRuntime(compiler, components, () -> "defaults-execution"), chain);
    }

    private static CompiledChain withVariable(CompiledChain base, VariableDefinition variable) {
        return new CompiledChain(
                base.code(), base.name(), base.version(), base.root(), List.of(variable),
                base.limits(), base.semanticHash()
        );
    }

    private static String deepPath(int depth) {
        StringBuilder path = new StringBuilder("vars");
        for (int index = 1; index < depth; index++) {
            path.append(".segment");
        }
        return path.toString();
    }

    private static Fixture profileFixture(VariableDefinition variable) {
        MutableComponentRegistry components = new MutableComponentRegistry();
        components.register(new CaptureProfileComponent());
        DefaultRuntimeCompiler compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        CompiledChain chain = compiler.compile(new IrDocument(
                "1.1",
                new ChainDefinition("profile-default", "Profile default", "1", profileNode(), List.of(variable)),
                ExecutionLimits.defaults(),
                UiMetadata.empty()
        ));
        return new Fixture(new TreeChainRuntime(compiler, components, () -> "profile-default-execution"), chain);
    }

    private static Fixture overlapFixture(List<VariableDefinition> variables) {
        return overlapFixture(variables, "profile");
    }

    private static Fixture overlapFixture(List<VariableDefinition> variables, String key) {
        MutableComponentRegistry components = new MutableComponentRegistry();
        components.register(new CaptureOverlapComponent(key));
        DefaultRuntimeCompiler compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        CompiledChain chain = compiler.compile(new IrDocument(
                "1.1",
                new ChainDefinition("overlap-default", "Overlap default", "1", overlapNode(), variables),
                ExecutionLimits.defaults(),
                UiMetadata.empty()
        ));
        return new Fixture(new TreeChainRuntime(compiler, components, () -> "overlap-default-execution"), chain);
    }

    private static Fixture listFixture(List<VariableDefinition> variables) {
        MutableComponentRegistry components = new MutableComponentRegistry();
        components.register(new CaptureItemsComponent());
        DefaultRuntimeCompiler compiler = new DefaultRuntimeCompiler(components, (code, version) -> null);
        CompiledChain chain = compiler.compile(new IrDocument(
                "1.1",
                new ChainDefinition("list-default", "List default", "1", listNode(), variables),
                ExecutionLimits.defaults(),
                UiMetadata.empty()
        ));
        return new Fixture(new TreeChainRuntime(compiler, components, () -> "list-default-execution"), chain);
    }

    private static List<VariableDefinition> overlappingDefinitions(
            boolean inputParentFirst,
            boolean localParentFirst,
            boolean outputParentFirst
    ) {
        return List.of(
                inputParentFirst ? inputParentDefinition() : inputChildDefinition(),
                inputParentFirst ? inputChildDefinition() : inputParentDefinition(),
                localParentFirst ? localParentDefinition() : localChildDefinition(),
                localParentFirst ? localChildDefinition() : localParentDefinition(),
                outputParentFirst ? outputParentDefinition() : outputChildDefinition(),
                outputParentFirst ? outputChildDefinition() : outputParentDefinition()
        );
    }

    private static List<VariableDefinition> scalarOverlappingDefinitions(boolean parentFirst) {
        return List.of(
                parentFirst ? scalarParentDefinition("input.profile", VariableDirection.INPUT)
                        : inputChildDefinition(),
                parentFirst ? inputChildDefinition()
                        : scalarParentDefinition("input.profile", VariableDirection.INPUT),
                parentFirst ? scalarParentDefinition("vars.profile", VariableDirection.LOCAL)
                        : localChildDefinition(),
                parentFirst ? localChildDefinition()
                        : scalarParentDefinition("vars.profile", VariableDirection.LOCAL),
                parentFirst ? scalarParentDefinition("output.profile", VariableDirection.OUTPUT)
                        : outputChildDefinition(),
                parentFirst ? outputChildDefinition()
                        : scalarParentDefinition("output.profile", VariableDirection.OUTPUT)
        );
    }

    private static List<VariableDefinition> listOverlappingDefinitions(boolean parentFirst) {
        return List.of(
                parentFirst ? itemParentDefinition("input", VariableDirection.INPUT)
                        : itemChildDefinition("input", VariableDirection.INPUT),
                parentFirst ? itemChildDefinition("input", VariableDirection.INPUT)
                        : itemParentDefinition("input", VariableDirection.INPUT),
                parentFirst ? itemParentDefinition("vars", VariableDirection.LOCAL)
                        : itemChildDefinition("vars", VariableDirection.LOCAL),
                parentFirst ? itemChildDefinition("vars", VariableDirection.LOCAL)
                        : itemParentDefinition("vars", VariableDirection.LOCAL),
                parentFirst ? itemParentDefinition("output", VariableDirection.OUTPUT)
                        : itemChildDefinition("output", VariableDirection.OUTPUT),
                parentFirst ? itemChildDefinition("output", VariableDirection.OUTPUT)
                        : itemParentDefinition("output", VariableDirection.OUTPUT)
        );
    }

    private static List<VariableDefinition> scalarListOverlappingDefinitions() {
        return List.of(
                profileDefinition("input.items", VariableDirection.INPUT, "base"),
                itemChildDefinition("input", VariableDirection.INPUT),
                profileDefinition("vars.items", VariableDirection.LOCAL, "base"),
                itemChildDefinition("vars", VariableDirection.LOCAL),
                profileDefinition("output.items", VariableDirection.OUTPUT, "base"),
                itemChildDefinition("output", VariableDirection.OUTPUT)
        );
    }

    private static List<VariableDefinition> internalScalarListOverlappingDefinitions() {
        return List.of(
                profileDefinition("input.items", VariableDirection.INPUT, Map.of("nested", "base")),
                profileDefinition("input.items.nested.0.name", VariableDirection.INPUT, "x"),
                profileDefinition("vars.items", VariableDirection.LOCAL, Map.of("nested", "base")),
                profileDefinition("vars.items.nested.0.name", VariableDirection.LOCAL, "x"),
                profileDefinition("output.items", VariableDirection.OUTPUT, Map.of("nested", "base")),
                profileDefinition("output.items.nested.0.name", VariableDirection.OUTPUT, "x")
        );
    }

    private static List<VariableDefinition> mapToListOverlappingDefinitions(boolean parentFirst) {
        return List.of(
                parentFirst ? profileDefinition("input.items", VariableDirection.INPUT, Map.of())
                        : itemChildDefinition("input", VariableDirection.INPUT),
                parentFirst ? itemChildDefinition("input", VariableDirection.INPUT)
                        : profileDefinition("input.items", VariableDirection.INPUT, Map.of()),
                parentFirst ? profileDefinition("vars.items", VariableDirection.LOCAL, Map.of())
                        : itemChildDefinition("vars", VariableDirection.LOCAL),
                parentFirst ? itemChildDefinition("vars", VariableDirection.LOCAL)
                        : profileDefinition("vars.items", VariableDirection.LOCAL, Map.of()),
                parentFirst ? profileDefinition("output.items", VariableDirection.OUTPUT, Map.of())
                        : itemChildDefinition("output", VariableDirection.OUTPUT),
                parentFirst ? itemChildDefinition("output", VariableDirection.OUTPUT)
                        : profileDefinition("output.items", VariableDirection.OUTPUT, Map.of())
        );
    }

    private static List<VariableDefinition> listToMapOverlappingDefinitions(boolean parentFirst) {
        return List.of(
                parentFirst ? profileDefinition("input.profile", VariableDirection.INPUT, List.of())
                        : profileDefinition("input.profile.name", VariableDirection.INPUT, "x"),
                parentFirst ? profileDefinition("input.profile.name", VariableDirection.INPUT, "x")
                        : profileDefinition("input.profile", VariableDirection.INPUT, List.of()),
                parentFirst ? profileDefinition("vars.profile", VariableDirection.LOCAL, List.of())
                        : profileDefinition("vars.profile.name", VariableDirection.LOCAL, "x"),
                parentFirst ? profileDefinition("vars.profile.name", VariableDirection.LOCAL, "x")
                        : profileDefinition("vars.profile", VariableDirection.LOCAL, List.of()),
                parentFirst ? profileDefinition("output.profile", VariableDirection.OUTPUT, List.of())
                        : profileDefinition("output.profile.name", VariableDirection.OUTPUT, "x"),
                parentFirst ? profileDefinition("output.profile.name", VariableDirection.OUTPUT, "x")
                        : profileDefinition("output.profile", VariableDirection.OUTPUT, List.of())
        );
    }

    private static VariableDefinition itemParentDefinition(String namespace, VariableDirection direction) {
        return profileDefinition(namespace + ".items", direction, List.of("base"));
    }

    private static VariableDefinition itemChildDefinition(String namespace, VariableDirection direction) {
        return profileDefinition(namespace + ".items.0.name", direction, "x");
    }

    private static VariableDefinition scalarParentDefinition(String path, VariableDirection direction) {
        return profileDefinition(path, direction, "base");
    }

    private static VariableDefinition inputParentDefinition() {
        return profileDefinition("input.profile", VariableDirection.INPUT, Map.of("name", "default", "locale", "en-US"));
    }

    private static VariableDefinition inputChildDefinition() {
        return profileDefinition("input.profile.locale", VariableDirection.INPUT, "zh-CN");
    }

    private static VariableDefinition localParentDefinition() {
        return profileDefinition("vars.profile", VariableDirection.LOCAL, Map.of("name", "default", "locale", "en-US"));
    }

    private static VariableDefinition localChildDefinition() {
        return profileDefinition("vars.profile.locale", VariableDirection.LOCAL, "zh-CN");
    }

    private static VariableDefinition outputParentDefinition() {
        return profileDefinition("output.profile", VariableDirection.OUTPUT, Map.of("name", "default", "locale", "en-US"));
    }

    private static VariableDefinition outputChildDefinition() {
        return profileDefinition("output.profile.locale", VariableDirection.OUTPUT, "zh-CN");
    }

    private static VariableDefinition profileDefinition(String path, VariableDirection direction, Object defaultValue) {
        return new VariableDefinition(path, defaultValue instanceof String ? "string" : "json", direction, false,
                defaultValue, MergePolicy.REJECT, null, null);
    }

    private static VariableDefinition variable(String path, VariableDirection direction, String source) {
        return new VariableDefinition(
                path,
                "json",
                direction,
                false,
                switch (source) {
                    case "input-default" -> inputDefault();
                    case "output-default" -> outputDefault();
                    case "local-default" -> localDefault();
                    default -> throw new IllegalArgumentException("unknown default");
                },
                MergePolicy.REJECT,
                null,
                null
        );
    }

    private static Object defaultValue(CompiledChain chain, String path) {
        return chain.variables().stream()
                .filter(variable -> path.equals(variable.path()))
                .findFirst()
                .orElseThrow()
                .defaultValue();
    }

    private static NodeDefinition captureNode() {
        return new NodeDefinition(
                "capture", NodeType.COMPONENT, null, List.of(), null, null, null, null, Map.of(), null,
                null, null, List.of(), null, "capture-defaults", Map.of(), null, null, null,
                null, null, null, null, Map.of(),
                Map.of("input", "output.capturedInput", "local", "output.capturedLocal",
                        "output", "output.capturedOutput"),
                null, null, null, null, Map.of(), null
        );
    }

    private static NodeDefinition profileNode() {
        return componentNode("capture-profile", "capture-profile");
    }

    private static NodeDefinition overlapNode() {
        return new NodeDefinition(
                "capture-overlap", NodeType.COMPONENT, null, List.of(), null, null, null, null, Map.of(), null,
                null, null, List.of(), null, "capture-overlap", Map.of(), null, null, null,
                null, null, null, null, Map.of(),
                Map.of("input", "output.capturedInput", "local", "output.capturedLocal",
                        "output", "output.capturedOutput"),
                null, null, null, null, Map.of(), null
        );
    }

    private static NodeDefinition listNode() {
        return new NodeDefinition(
                "capture-items", NodeType.COMPONENT, null, List.of(), null, null, null, null, Map.of(), null,
                null, null, List.of(), null, "capture-items", Map.of(), null, null, null,
                null, null, null, null, Map.of(),
                Map.of("input", "output.capturedInput", "local", "output.capturedLocal",
                        "output", "output.capturedOutput"),
                null, null, null, null, Map.of(), null
        );
    }

    private static void assertCapturedItems(ExecutionResult result, Object expected) {
        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(expected, result.output().get("capturedInput"));
        assertEquals(expected, result.output().get("capturedLocal"));
        assertEquals(expected, result.output().get("capturedOutput"));
    }

    private static void assertCapturedProfiles(ExecutionResult result, Object expected) {
        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(expected, result.output().get("capturedInput"));
        assertEquals(expected, result.output().get("capturedLocal"));
        assertEquals(expected, result.output().get("capturedOutput"));
    }

    private static NodeDefinition whenNode() {
        return new NodeDefinition(
                "parallel", NodeType.WHEN, null, List.of(componentNode("first-node", "first"),
                componentNode("second-node", "second")), null, null, null, null, Map.of(), null,
                null, null, List.of(), null, null, Map.of(), null, "ALL", "WAIT_ALL", null,
                null, null, null, Map.of(), Map.of(), null, null, null, null, Map.of(), null
        );
    }

    private static NodeDefinition componentNode(String id, String component) {
        return new NodeDefinition(
                id, NodeType.COMPONENT, null, List.of(), null, null, null, null, Map.of(), null,
                null, null, List.of(), null, component, Map.of(), null, null, null, null,
                null, null, null, Map.of(), Map.of(), null, null, null, null, Map.of(), null
        );
    }

    private static Map<String, Object> inputDefault() {
        return Map.of("nestedList", List.of(Map.of("source", "input-default")));
    }

    private static List<Object> outputDefault() {
        return List.of(Map.of("source", "output-default"));
    }

    private static Map<String, Object> localDefault() {
        return Map.of("nestedList", List.of(Map.of("source", "local-default")));
    }

    private record Fixture(TreeChainRuntime runtime, CompiledChain chain) {
    }

    private static final class CaptureDefaultsComponent implements RuntimeComponent {
        @Override
        public String code() {
            return "capture-defaults";
        }

        @Override
        public ComponentKind kind() {
            return ComponentKind.ACTION;
        }

        @Override
        public ComponentContract contract() {
            return new ComponentContract(
                    Set.of("input.inputDefault", "vars.localDefault"),
                    Set.of("output.capturedInput", "output.capturedLocal"),
                    Map.of()
            );
        }

        @Override
        public ComponentResult execute(ComponentRequest request) {
            Map<String, Object> value = new LinkedHashMap<>();
            value.put("input", request.input().get("input.inputDefault"));
            value.put("local", request.input().get("vars.localDefault"));
            value.put("output", request.input().get("output.outputDefault"));
            request.vars().set("vars.localDefault.nestedList.0.source", "mutated-local");
            request.vars().set("output.outputDefault.0.source", "mutated-output");
            return new ValueResult(value);
        }
    }

    private static final class CaptureProfileComponent implements RuntimeComponent {
        @Override
        public String code() {
            return "capture-profile";
        }

        @Override
        public ComponentKind kind() {
            return ComponentKind.ACTION;
        }

        @Override
        public ComponentContract contract() {
            return new ComponentContract(Set.of("input.profile"), Set.of("output.profile"), Map.of());
        }

        @Override
        public ComponentResult execute(ComponentRequest request) {
            request.vars().set("output.profile", request.input().get("input.profile"));
            return VoidResult.INSTANCE;
        }
    }

    private static final class CaptureOverlapComponent implements RuntimeComponent {
        private final String key;

        private CaptureOverlapComponent(String key) {
            this.key = key;
        }

        @Override
        public String code() {
            return "capture-overlap";
        }

        @Override
        public ComponentKind kind() {
            return ComponentKind.ACTION;
        }

        @Override
        public ComponentContract contract() {
            return new ComponentContract(
                    Set.of("input." + key, "vars." + key, "output." + key),
                    Set.of("output.capturedInput", "output.capturedLocal", "output.capturedOutput"),
                    Map.of()
            );
        }

        @Override
        public ComponentResult execute(ComponentRequest request) {
            Map<String, Object> values = new LinkedHashMap<>();
            values.put("input", request.input().get("input." + key));
            values.put("local", request.input().get("vars." + key));
            values.put("output", request.input().get("output." + key));
            return new ValueResult(values);
        }
    }

    private static final class CaptureItemsComponent implements RuntimeComponent {
        @Override
        public String code() {
            return "capture-items";
        }

        @Override
        public ComponentKind kind() {
            return ComponentKind.ACTION;
        }

        @Override
        public ComponentContract contract() {
            return new ComponentContract(
                    Set.of("input.items", "vars.items", "output.items"),
                    Set.of("output.capturedInput", "output.capturedLocal", "output.capturedOutput"),
                    Map.of()
            );
        }

        @Override
        public ComponentResult execute(ComponentRequest request) {
            Map<String, Object> values = new LinkedHashMap<>();
            values.put("input", request.input().get("input.items"));
            values.put("local", request.input().get("vars.items"));
            values.put("output", request.input().get("output.items"));
            return new ValueResult(values);
        }
    }

    private record OutputComponent(String code, int value) implements RuntimeComponent {
        @Override
        public ComponentKind kind() {
            return ComponentKind.ACTION;
        }

        @Override
        public ComponentContract contract() {
            return new ComponentContract(Set.of(), Set.of("output.value"), Map.of());
        }

        @Override
        public ComponentResult execute(ComponentRequest request) {
            request.vars().set("output.value", value);
            return VoidResult.INSTANCE;
        }
    }

    private record CountingComponent(AtomicInteger calls) implements RuntimeComponent {
        @Override
        public String code() {
            return "counting";
        }

        @Override
        public ComponentKind kind() {
            return ComponentKind.ACTION;
        }

        @Override
        public ComponentContract contract() {
            return new ComponentContract(Set.of(), Set.of(), Map.of());
        }

        @Override
        public ComponentResult execute(ComponentRequest request) {
            calls.incrementAndGet();
            return VoidResult.INSTANCE;
        }
    }
}
