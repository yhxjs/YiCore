/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.normalize;

import com.yicore.engine.action.ActionMethodMeta;
import com.yicore.engine.action.ActionParamMeta;
import com.yicore.engine.action.ActionRegistry;
import com.yicore.runtime.ir.NodeDefinition;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ComponentNodeNormalizerTest {

    @Test
    void unknownFieldsAreRejectedInStableSortedOrder() {
        ComponentNodeNormalizer normalizer = normalizer(String.class);
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("zUnknown", true);
        raw.put("aUnknown", true);
        raw.put("targetVar", "x");

        ComponentNormalizationException failure = assertThrows(ComponentNormalizationException.class,
                () -> normalizer.normalize("node", "varAssign", raw));

        assertEquals("aUnknown", failure.field());
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void rawConfigMustBeStringKeyedPlainJson() {
        Map raw = new LinkedHashMap();
        raw.put(1, "value");

        assertThrows(ComponentNormalizationException.class,
                () -> normalizer(String.class).normalize("node", "varAssign", raw));
    }

    @Test
    void resilienceAcceptsOnlyBoundedIntegerNumbers() {
        ComponentNodeNormalizer normalizer = normalizer(String.class);
        Map<String, Object> base = Map.of("targetVar", "x");

        assertEquals(300_000, normalizer.normalize("n", "varAssign", with(base, "timeoutMs", 300_000))
                .resilience().timeoutMs());
        assertThrows(ComponentNormalizationException.class,
                () -> normalizer.normalize("n", "varAssign", with(base, "timeoutMs", "1")));
        assertThrows(ComponentNormalizationException.class,
                () -> normalizer.normalize("n", "varAssign", with(base, "timeoutMs", -1)));
        assertThrows(ComponentNormalizationException.class,
                () -> normalizer.normalize("n", "varAssign", with(base, "timeoutMs", 300_001)));
        assertThrows(ComponentNormalizationException.class,
                () -> normalizer.normalize("n", "varAssign", with(base, "maxRetries", 11)));
        assertThrows(ComponentNormalizationException.class,
                () -> normalizer.normalize("n", "varAssign", with(base, "retryIntervalMs", 60_001)));
    }

    @Test
    void variableIdsAreValidatedAndBecomeWholeValueOutputPaths() {
        ComponentNodeNormalizer normalizer = normalizer(String.class);

        NormalizedComponentNode normalized = normalizer.normalize(
                "node", "varAssign", Map.of("targetVar", "result_1", "value", 7));

        assertEquals(Map.of("value", "vars.result_1"), normalized.outputMap());
        assertEquals(7, assertInstanceOf(VarAssignConfig.class, normalized.typedConfig()).value());
        assertThrows(ComponentNormalizationException.class,
                () -> normalizer.normalize("node", "varAssign", Map.of("targetVar", "vars.result")));
        assertThrows(ComponentNormalizationException.class,
                () -> normalizer.normalize("node", "varAssign", Map.of("targetVar", "bad-name")));
    }

    @Test
    void httpAtomicConfigurationIsRejected() {
        var config = Map.<String, Object>of("url", "https://example.test", "method", "GET");
        var failure = assertThrows(ComponentNormalizationException.class,
                () -> normalizer(String.class).normalize("node", "httpRequest", config));
        assertEquals("componentCode", failure.field());
        assertThrows(ComponentNormalizationException.class,
                () -> new NormalizedComponentConfigCodec().decode("httpRequest", config));
    }

    @Test
    void omittedAndExplicitNullVarValuesShareCanonicalShape() {
        ComponentNodeNormalizer normalizer = normalizer(String.class);

        NormalizedComponentNode omitted = normalizer.normalize("n", "varAssign", Map.of("targetVar", "x"));
        Map<String, Object> explicitRaw = new LinkedHashMap<>();
        explicitRaw.put("targetVar", "x");
        explicitRaw.put("value", null);
        NormalizedComponentNode explicit = normalizer.normalize("n", "varAssign", explicitRaw);

        assertEquals(omitted.canonicalConfig(), explicit.canonicalConfig());
        assertFalse(omitted.canonicalConfig().containsKey("value"));
        assertEquals(new VarAssignConfig(null), omitted.typedConfig());
    }



    @Test
    void conditionAndActionRejectRetries() {
        ComponentNodeNormalizer normalizer = normalizer(String.class);

        assertThrows(ComponentNormalizationException.class, () -> normalizer.normalize(
                "n", "conditionJudge", Map.of("expression", Map.of("logic", "RULE", "leftPath", "$.vars.x", "operator", "EQ", "rightLiteral", 1), "maxRetries", 1)));
        assertThrows(ComponentNormalizationException.class, () -> normalizer.normalize(
                "n", "actionTrigger", Map.of(
                        "subjectCode", "subject", "actionCode", "action", "maxRetries", 1)));
    }

    @Test
    void actionMetadataIsValidatedBeforeSkipNodeCanBeBuilt() {
        ComponentNodeNormalizer valid = normalizer(String.class);

        NormalizedComponentNode normalized = valid.normalize("n", "actionTrigger", Map.of(
                "subjectCode", " subject ",
                "actionCode", " action ",
                "params", Map.of("value", "${x}"),
                "outputVar", "result",
                "failOnError", false,
                "subjectName", "display only"
        ));

        ActionTriggerConfig config = assertInstanceOf(ActionTriggerConfig.class, normalized.typedConfig());
        assertFalse(config.failOnError());
        assertFalse(config.voidReturn());
        assertTrue(normalized.skipActionFailure());
        assertEquals(Map.of("value", "vars.result"), normalized.outputMap());

        var codec = new NormalizedComponentConfigCodec();
        assertEquals(config, codec.decode("actionTrigger", normalized.canonicalConfig()));
        for (String field : List.of("failOnError", "voidReturn", "routeStrategy", "actionContractHash")) {
            var incomplete = new LinkedHashMap<>(normalized.canonicalConfig());
            incomplete.remove(field);
            assertThrows(ComponentNormalizationException.class, () -> codec.decode("actionTrigger", incomplete), field);
        }

        ComponentNodeNormalizer missing = new ComponentNodeNormalizer(mock(ActionRegistry.class));
        assertThrows(ComponentNormalizationException.class, () -> missing.normalize(
                "n", "actionTrigger", Map.of(
                        "subjectCode", "subject", "actionCode", "action", "failOnError", false)));
    }

    @Test
    void actionParameterTypesMustMatchTheRegisteredGatewayContract() {
        ActionRegistry registry = mock(ActionRegistry.class);
        ActionParamMeta param = new ActionParamMeta();
        param.setName("value");
        ActionMethodMeta action = new ActionMethodMeta();
        action.setCode("action");
        action.setParams(List.of(param));
        when(registry.getAction("subject", "action")).thenReturn(action);
        ComponentNodeNormalizer normalizer = new ComponentNodeNormalizer(registry);
        Map<String, Object> config = Map.of("subjectCode", "subject", "actionCode", "action");
        for (String type : List.of("string", "number", "boolean", "json")) {
            param.setType(type);
            assertInstanceOf(ActionTriggerConfig.class, normalizer.normalize("n", "actionTrigger", config).typedConfig());
        }
        for (String type : java.util.Arrays.asList(null, "", "STRING", "Number", "BOOLEAN", "JSON", "integer", "object", "array")) {
            param.setType(type);
            assertThrows(ComponentNormalizationException.class, () -> normalizer.normalize("n", "actionTrigger", config), "type=" + type);
        }
    }

    @Test
    void publishedActionConfigurationBindsParameterSemanticsButNotDisplayMetadata() {
        ActionRegistry registry = mock(ActionRegistry.class);
        ActionParamMeta param = new ActionParamMeta();
        param.setName("id"); param.setType("number"); param.setDefaultValue("7"); param.setEnumOptions(List.of());
        ActionMethodMeta action = new ActionMethodMeta();
        action.setCode("action"); action.setParams(List.of(param));
        when(registry.getAction("subject", "action")).thenReturn(action);
        var normalizer = new ComponentNodeNormalizer(registry);
        var raw = Map.<String, Object>of("subjectCode", "subject", "actionCode", "action");
        var original = normalizer.normalize("n", "actionTrigger", raw).canonicalConfig();
        assertTrue(original.get("actionContractHash") instanceof String);
        action.setName("Renamed"); param.setLabel("Renamed field");
        assertEquals(original, normalizer.normalize("n", "actionTrigger", raw).canonicalConfig());
        param.setType("string");
        org.junit.jupiter.api.Assertions.assertNotEquals(original,
                normalizer.normalize("n", "actionTrigger", raw).canonicalConfig());
    }

    @Test
    void voidActionNeverCreatesOutputMap() {
        NormalizedComponentNode normalized = normalizer(void.class).normalize("n", "actionTrigger", Map.of(
                "subjectCode", "subject", "actionCode", "action", "outputVar", "ignored"));

        assertTrue(assertInstanceOf(ActionTriggerConfig.class, normalized.typedConfig()).voidReturn());
        assertEquals(Map.of(), normalized.outputMap());
    }

    @Test
    void canonicalConfigAndNodeAreIndependentOfInputMapOrder() {
        ComponentNodeNormalizer normalizer = normalizer(String.class);
        Map<String, Object> first = new LinkedHashMap<>();
        first.put("targetVar", "x");
        first.put("value", Map.of("b", 2, "a", 1));
        Map<String, Object> second = new LinkedHashMap<>();
        second.put("value", Map.of("a", 1, "b", 2));
        second.put("targetVar", "x");

        NormalizedComponentNode left = normalizer.normalize("n", "varAssign", first);
        NormalizedComponentNode right = normalizer.normalize("n", "varAssign", second);
        RuntimeNodeFactory factory = new RuntimeNodeFactory();
        NodeDefinition leftNode = factory.component(left, null);
        NodeDefinition rightNode = factory.component(right, null);

        assertEquals(left.canonicalConfig(), right.canonicalConfig());
        assertEquals(leftNode, rightNode);
    }

    private static ComponentNodeNormalizer normalizer(Class<?> returnType) {
        ActionRegistry registry = mock(ActionRegistry.class);
        ActionMethodMeta action = new ActionMethodMeta();
        action.setCode("action");
        action.setVoidReturn(returnType == void.class || returnType == Void.class);
        action.setParams(List.of());
        when(registry.getAction("subject", "action")).thenReturn(action);
        return new ComponentNodeNormalizer(registry);
    }

    private static Map<String, Object> with(Map<String, Object> source, String key, Object value) {
        Map<String, Object> copy = new LinkedHashMap<>(source);
        copy.put(key, value);
        return copy;
    }
}
