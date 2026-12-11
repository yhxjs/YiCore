/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.service;

import com.yicore.engine.action.ActionMethodMeta;
import com.yicore.engine.action.ActionRegistry;
import com.yicore.engine.domain.dto.YcComponentTryRunRequest;
import com.yicore.engine.domain.vo.YcComponentTryRunResultVO;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.runtime.normalize.ComponentNodeNormalizer;
import com.yicore.engine.runtime.normalize.RuntimeNodeFactory;
import com.yicore.engine.service.impl.ComponentTryRunServiceImpl;
import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.compile.CompileException;
import com.yicore.runtime.compile.DefaultRuntimeCompiler;
import com.yicore.runtime.component.BooleanResult;
import com.yicore.runtime.component.ComponentContract;
import com.yicore.runtime.component.ComponentKind;
import com.yicore.runtime.component.ComponentRequest;
import com.yicore.runtime.component.ComponentResult;
import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.component.RuntimeComponent;
import com.yicore.runtime.component.ValueResult;
import com.yicore.runtime.component.VoidResult;
import com.yicore.runtime.error.ErrorCategory;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.error.ExecutionError;
import com.yicore.runtime.execute.ChainRuntime;
import com.yicore.runtime.execute.ExecutionOptions;
import com.yicore.runtime.execute.ExecutionResult;
import com.yicore.runtime.execute.ExecutionStatus;
import com.yicore.runtime.execute.TreeChainRuntime;
import com.yicore.runtime.ir.ChainDefinition;
import com.yicore.runtime.ir.NodeDefinition;
import com.yicore.runtime.ir.NodeType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static com.yicore.runtime.trace.RedactingTraceSink.REDACTED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ComponentTryRunServiceTest {

    private MutableComponentRegistry registry;
    private Map<String, FakeComponent> components;
    private ComponentNodeNormalizer normalizer;
    private RecordingRuntime runtime;
    private ComponentTryRunService service;

    @BeforeEach
    void setUp() {
        registry = new MutableComponentRegistry();
        components = new LinkedHashMap<>();
        register("varAssign", ComponentKind.ACTION, request -> new ValueResult("var-value"));
        register("actionTrigger", ComponentKind.ACTION, request ->
                Boolean.TRUE.equals(request.config().get("voidReturn"))
                        ? VoidResult.INSTANCE : new ValueResult("action-value"));
        register("conditionJudge", ComponentKind.CONDITION, request -> new BooleanResult(true));
        normalizer = normalizer();
        runtime = recordingRuntime(registry);
        service = newService(registry, runtime);
    }

    @Test
    void dtoLeavesMockContextShapeValidationToService() throws Exception {
        assertSame(Object.class, YcComponentTryRunRequest.class.getDeclaredField("mockContext").getType());
    }

    @Test
    void requestAndComponentIdMustIdentifyRegisteredAllowlistedComponent() {
        EnginePlatformException missingRequest = assertThrows(
                EnginePlatformException.class, () -> service.tryRun(null));
        assertEquals(EngineErrorCode.INVALID_REQUEST, missingRequest.code());
        assertThrows(EnginePlatformException.class, () -> service.tryRun(request("  ", Map.of(), null)));

        MutableComponentRegistry missingRegistry = new MutableComponentRegistry();
        assertThrows(EnginePlatformException.class, () ->
                newService(missingRegistry, recordingRuntime(missingRegistry))
                        .tryRun(request("varAssign", Map.of("targetVar", "result"), null)));

        register("httpRequest", ComponentKind.ACTION, ignored -> VoidResult.INSTANCE);
        assertEquals(EngineErrorCode.INVALID_REQUEST, assertThrows(EnginePlatformException.class,
                () -> service.tryRun(request("httpRequest", Map.of("url", "https://example.test"), null))).code());

        FakeComponent custom = new FakeComponent(
                "customBiz", ComponentKind.ACTION, ignored -> VoidResult.INSTANCE);
        registry.register(custom);
        assertThrows(EnginePlatformException.class, () ->
                service.tryRun(request("customBiz", Map.of(), null)));
    }

    @Test
    void cmpDataAcceptsOnlyPlainJsonObjects() {
        assertFalse(service.tryRun(request("varAssign", null, null)).isSuccess());
        assertCmpDataRejected("  ");
        assertCmpDataRejected("{\"targetVar\":\"x\",\"value\":1}");
        assertTrue(service.tryRun(request(
                "varAssign", Map.of("targetVar", "x", "value", 1), null)).isSuccess());

        assertCmpDataRejected("{broken");
        assertCmpDataRejected("[]");
        assertCmpDataRejected("1");
        assertCmpDataRejected(List.of());
        assertCmpDataRejected(1);
        assertCmpDataRejected(rawMap(1, "value"));
        assertCmpDataRejected(Map.of("targetVar", "x", "value", new Object()));
    }

    @Test
    void mockContextAcceptsOnlyStringKeyedPlainJsonObjectsAndIsDefensivelyCopied() {
        assertTrue(service.tryRun(request(
                "varAssign", Map.of("targetVar", "x", "value", 1), null)).isSuccess());

        Map<String, Object> context = new LinkedHashMap<>();
        context.put("nested", new LinkedHashMap<>(Map.of("value", 1)));
        YcComponentTryRunRequest valid = request(
                "varAssign", Map.of("targetVar", "x", "value", 1), context);
        YcComponentTryRunResultVO result = service.tryRun(valid);
        @SuppressWarnings("unchecked")
        Map<String, Object> nestedBefore = (Map<String, Object>) result.getContextBefore().get("nested");
        @SuppressWarnings("unchecked")
        Map<String, Object> originalNested = (Map<String, Object>) context.get("nested");
        originalNested.put("value", 2);
        assertEquals(1, nestedBefore.get("value"));

        assertMockContextRejected("not-an-object");
        assertMockContextRejected(List.of());
        assertMockContextRejected(1);
        assertMockContextRejected(rawMap(1, "value"));
        assertMockContextRejected(Map.of("bad", new Object()));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("outputCases")
    void fiveComponentsUseTemporaryOutputMappings(
            String componentCode,
            Map<String, Object> config,
            String outputKey,
            Object expectedValue
    ) {
        Map<String, Object> before = Map.of(outputKey, "old", "inputOnly", 9);

        YcComponentTryRunResultVO result = service.tryRun(request(componentCode, config, before));

        assertTrue(result.isSuccess());
        assertEquals("试跑成功", result.getMessage());
        assertNull(result.getErrorMsg());
        assertEquals(before, result.getContextBefore());
        assertEquals(expectedValue, result.getContextAfter().get(outputKey));
        assertEquals(9, result.getContextAfter().get("inputOnly"));
        assertEquals(1, countComponents(runtime.definition.root()));
        ComponentRequest componentRequest = components.get(componentCode).lastRequest.get();
        assertNotNull(componentRequest);
        assertEquals("old", componentRequest.input().get("input." + outputKey));
        assertFalse(componentRequest.vars().contains("vars." + outputKey));
    }

    @Test
    void componentsWithoutTemporaryMappingDoNotExposeTheirResult() {
        List<YcComponentTryRunRequest> requests = List.of(
                request("actionTrigger", Map.of(
                        "subjectCode", "subject", "actionCode", "value"), Map.of("keep", 1)),
                request("actionTrigger", Map.of(
                        "subjectCode", "subject", "actionCode", "void", "outputVar", "ignored"),
                        Map.of("keep", 1))
        );

        for (YcComponentTryRunRequest request : requests) {
            YcComponentTryRunResultVO result = service.tryRun(request);
            assertTrue(result.isSuccess());
            assertEquals(Map.of("keep", 1), result.getContextAfter());
            assertEquals(1, countComponents(runtime.definition.root()));
        }
    }

    @Test
    void failOnErrorFalseAddsOnlyTheFormalTryCatchControlWrapper() {
        YcComponentTryRunResultVO result = service.tryRun(request("actionTrigger", Map.of(
                "subjectCode", "subject",
                "actionCode", "value",
                "failOnError", false,
                "outputVar", "result"
        ), null));

        assertTrue(result.isSuccess(), result.getErrorMsg());
        NodeDefinition root = runtime.definition.root();
        assertEquals(NodeType.TRY, root.type());
        assertEquals(NodeType.COMPONENT, root.body().type());
        assertEquals(List.of(ErrorCodes.COMPONENT_ACTION_FAILED), root.catchMatch());
        assertEquals(NodeType.THEN, root.catchBody().type());
        assertTrue(root.catchBody().children().isEmpty());
        assertEquals(1, countComponents(root));
    }

    @Test
    void normalizationFailureReturnsStableSafeResponseWithoutEnteringRuntime() {
        Map<String, Object> before = Map.of("password", "visible-in-context");

        YcComponentTryRunResultVO result = service.tryRun(request(
                "varAssign", Map.of("targetVar", "bad-name"), before));

        assertFalse(result.isSuccess());
        assertEquals("试跑失败", result.getMessage());
        assertEquals("YC-COMPONENT-FAILED: Invalid component configuration: targetVar", result.getErrorMsg());
        assertEquals(before, result.getContextBefore());
        assertEquals(before, result.getContextAfter());
        assertEquals(0L, result.getDurationMs());
        assertNull(runtime.definition);
    }

    @Test
    void compileFailurePreservesStableCompilerCodeAndSanitizesMessage() {
        ChainRuntime compileFailure = new ChainRuntime() {
            @Override
            public CompiledChain compile(ChainDefinition definition) {
                throw new CompileException(ErrorCodes.COMPILE_SCHEMA,
                        "invalid config {\"token\":\"compile-secret\"}");
            }

            @Override
            public ExecutionResult execute(
                    CompiledChain chain,
                    Map<String, Object> input,
                    ExecutionOptions options
            ) {
                throw new AssertionError("execute must not be called after compile failure");
            }
        };
        ComponentTryRunService failingService = newService(registry, compileFailure);
        Map<String, Object> before = Map.of("keep", 1);

        YcComponentTryRunResultVO result = failingService.tryRun(request(
                "varAssign", Map.of("targetVar", "x", "value", 1), before));

        assertFalse(result.isSuccess());
        assertEquals("试跑失败", result.getMessage());
        String prefix = "YC-COMPILE-SCHEMA: ";
        assertEquals(prefix + "invalid config {\"token\":" + REDACTED + "}", result.getErrorMsg());
        assertFalse(result.getErrorMsg().contains("compile-secret"));
        assertTrue(result.getErrorMsg().getBytes(StandardCharsets.UTF_8).length
                <= prefix.length() + 2_000);
        assertEquals(before, result.getContextBefore());
        assertEquals(before, result.getContextAfter());
        assertEquals(0L, result.getDurationMs());
    }

    @Test
    void executionFailureMergesOutputUsesRuntimeDurationAndSanitizesMessage() {
        ExecutionError error = new ExecutionError(
                ErrorCodes.COMPONENT_FAILED,
                "remote failed {\"authorization\":\"Bearer secret\"}",
                "try-component",
                "varAssign",
                ErrorCategory.COMPONENT,
                false,
                Map.of(),
                List.of()
        );
        ExecutionResult execution = new ExecutionResult(
                "execution", "component-try-run", "1", ExecutionStatus.FAILED,
                Map.of("same", "runtime", "created", 2), error, List.of(), 17, false);
        ResultRuntime failingRuntime = new ResultRuntime(realRuntime(registry), execution);
        ComponentTryRunService failingService = newService(registry, failingRuntime);

        YcComponentTryRunResultVO result = failingService.tryRun(request(
                "varAssign", Map.of("targetVar", "same", "value", 1),
                Map.of("same", "input", "keep", true)));

        assertFalse(result.isSuccess());
        assertEquals("试跑失败", result.getMessage());
        String prefix = "YC-COMPONENT-FAILED: ";
        assertEquals(prefix + "remote failed {\"authorization\":" + REDACTED + "}",
                result.getErrorMsg());
        assertFalse(result.getErrorMsg().contains("Bearer secret"));
        assertTrue(result.getErrorMsg().getBytes(StandardCharsets.UTF_8).length
                <= prefix.length() + 2_000);
        assertEquals(Map.of("same", "runtime", "keep", true, "created", 2), result.getContextAfter());
        assertEquals(17L, result.getDurationMs());
        assertDefaults(failingRuntime.options);
    }

    @ParameterizedTest
    @MethodSource("terminalFailures")
    void timeoutAndCancellationResultsPreserveRuntimeStatusErrors(
            ExecutionStatus status,
            String code,
            ErrorCategory category
    ) {
        ExecutionError error = new ExecutionError(
                code, "terminal", "try-component", null, category, false, Map.of(), List.of());
        ExecutionResult execution = new ExecutionResult(
                "execution", "component-try-run", "1", status, Map.of(), error, List.of(), 3, false);
        ResultRuntime terminalRuntime = new ResultRuntime(realRuntime(registry), execution);
        ComponentTryRunService terminalService = newService(registry, terminalRuntime);

        YcComponentTryRunResultVO result = terminalService.tryRun(request(
                "varAssign", Map.of("targetVar", "x", "value", 1), null));

        assertFalse(result.isSuccess());
        assertEquals(code + ": terminal", result.getErrorMsg());
        assertEquals(3L, result.getDurationMs());
    }

    @Test
    void realRuntimeTimeoutIsReturnedAsFailure() {
        components.get("varAssign").behavior = request -> {
            // 1s 已远超 20ms 超时窗：既能验证"睡眠被打断"，又把最坏墙钟从 10s 压到 1s
            Thread.sleep(1_000);
            return new ValueResult("late");
        };

        YcComponentTryRunResultVO result = service.tryRun(request("varAssign", Map.of(
                "targetVar", "response",
                "timeoutMs", 20
        ), null));

        assertFalse(result.isSuccess());
        assertTrue(result.getErrorMsg().startsWith(ErrorCodes.RUNTIME_TIMEOUT + ": "));
        assertTrue(result.getDurationMs() >= 0);
    }

    @Test
    void tryRunUsesDefaultsNoopTraceAndDoesNotPublishIntoRegistry() {
        int componentCount = registry.descriptors().size();

        YcComponentTryRunResultVO result = service.tryRun(request(
                "varAssign", Map.of("targetVar", "x", "value", 1), null));

        assertTrue(result.isSuccess());
        assertEquals(componentCount, registry.descriptors().size());
        assertDefaults(runtime.options);
        assertEquals("component-try-run", runtime.definition.code());
    }

    private void assertCmpDataRejected(Object cmpData) {
        assertThrows(EnginePlatformException.class,
                () -> service.tryRun(request("varAssign", cmpData, null)));
    }

    private void assertMockContextRejected(Object mockContext) {
        assertThrows(EnginePlatformException.class, () -> service.tryRun(request(
                "varAssign", Map.of("targetVar", "x", "value", 1), mockContext)));
    }

    private void register(
            String code,
            ComponentKind kind,
            ThrowingHandler initialBehavior
    ) {
        FakeComponent component = new FakeComponent(code, kind, initialBehavior);
        registry.register(component);
        components.put(code, component);
    }

    private static ComponentNodeNormalizer normalizer() {
        ActionRegistry actions = mock(ActionRegistry.class);
        ActionMethodMeta value = action(String.class);
        ActionMethodMeta voidAction = action(void.class);
        when(actions.getAction("subject", "value")).thenReturn(value);
        when(actions.getAction("subject", "void")).thenReturn(voidAction);
        return new ComponentNodeNormalizer(actions);
    }

    private static ActionMethodMeta action(Class<?> returnType) {
        ActionMethodMeta action = new ActionMethodMeta();
        action.setCode("action");
        action.setVoidReturn(returnType == void.class || returnType == Void.class);
        action.setParams(List.of());
        return action;
    }

    private ComponentTryRunService newService(
            MutableComponentRegistry componentRegistry,
            ChainRuntime chainRuntime
    ) {
        try {
            Constructor<ComponentTryRunServiceImpl> constructor = ComponentTryRunServiceImpl.class
                    .getConstructor(
                            MutableComponentRegistry.class,
                            ComponentNodeNormalizer.class,
                            RuntimeNodeFactory.class,
                            ChainRuntime.class,
                            com.yicore.engine.security.ResourceAccessService.class
                    );
            return constructor.newInstance(
                    componentRegistry, normalizer, new RuntimeNodeFactory(), chainRuntime,
                    mock(com.yicore.engine.security.ResourceAccessService.class));
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError("ComponentTryRunServiceImpl must use the runtime constructor", failure);
        }
    }

    private static RecordingRuntime recordingRuntime(MutableComponentRegistry registry) {
        return new RecordingRuntime(realRuntime(registry));
    }

    private static ChainRuntime realRuntime(MutableComponentRegistry registry) {
        DefaultRuntimeCompiler compiler = new DefaultRuntimeCompiler(registry, (code, version) -> null);
        return new TreeChainRuntime(compiler, registry, () -> "try-run-execution");
    }

    private static YcComponentTryRunRequest request(
            String componentId,
            Object cmpData,
            Object mockContext
    ) {
        YcComponentTryRunRequest request = new YcComponentTryRunRequest();
        request.setComponentId(componentId);
        request.setCmpData(cmpData);
        if (mockContext != null) {
            setMockContext(request, mockContext);
        }
        return request;
    }

    private static void setMockContext(YcComponentTryRunRequest request, Object mockContext) {
        try {
            Method setter = YcComponentTryRunRequest.class.getMethod("setMockContext", Object.class);
            setter.invoke(request, mockContext);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError("mockContext setter must accept Object", failure);
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static Map<String, Object> rawMap(Object key, Object value) {
        Map raw = new LinkedHashMap();
        raw.put(key, value);
        return raw;
    }

    private static void assertDefaults(ExecutionOptions options) {
        assertNotNull(options);
        ExecutionOptions defaults = ExecutionOptions.defaults();
        assertEquals(defaults.traceSink().getClass(), options.traceSink().getClass());
        assertNull(options.executor());
        assertNull(options.limitsOverride());
    }

    private static long countComponents(NodeDefinition node) {
        if (node == null) {
            return 0;
        }
        long count = node.type() == NodeType.COMPONENT ? 1 : 0;
        List<NodeDefinition> nested = new ArrayList<>(node.children());
        nested.add(node.body());
        nested.add(node.condition());
        nested.add(node.thenBranch());
        nested.add(node.elseBranch());
        nested.addAll(node.cases().values());
        nested.add(node.defaultCase());
        nested.add(node.catchBody());
        nested.add(node.finallyBody());
        for (NodeDefinition child : nested) {
            count += countComponents(child);
        }
        return count;
    }

    private static Stream<Arguments> outputCases() {
        return Stream.of(
                Arguments.of("varAssign",
                        Map.of("targetVar", "same", "value", 1), "same", "var-value"),
                Arguments.of("actionTrigger",
                        Map.of("subjectCode", "subject", "actionCode", "value", "outputVar", "action"),
                        "action", "action-value"),
                Arguments.of("conditionJudge",
                        Map.of("expression", Map.of("logic", "RULE", "leftPath", "$.input.flag", "operator", "EQ", "rightLiteral", true)),
                        "result", true)
        );
    }

    private static Stream<Arguments> terminalFailures() {
        return Stream.of(
                Arguments.of(ExecutionStatus.TIMED_OUT, ErrorCodes.RUNTIME_TIMEOUT, ErrorCategory.TIMEOUT),
                Arguments.of(ExecutionStatus.CANCELLED, ErrorCodes.RUNTIME_CANCELLED, ErrorCategory.CANCELLED)
        );
    }

    @FunctionalInterface
    private interface ThrowingHandler {
        ComponentResult execute(ComponentRequest request) throws Exception;
    }

    private static final class FakeComponent implements RuntimeComponent {
        private final String code;
        private final ComponentKind kind;
        private final AtomicReference<ComponentRequest> lastRequest = new AtomicReference<>();
        private ThrowingHandler behavior;

        private FakeComponent(String code, ComponentKind kind, ThrowingHandler behavior) {
            this.code = code;
            this.kind = kind;
            this.behavior = behavior;
        }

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
            return new ComponentContract(Set.of(), Set.of(), Map.of());
        }

        @Override
        public ComponentResult execute(ComponentRequest request) throws Exception {
            lastRequest.set(request);
            return behavior.execute(request);
        }
    }

    private static final class RecordingRuntime implements ChainRuntime {
        private final ChainRuntime delegate;
        private ChainDefinition definition;
        private ExecutionOptions options;

        private RecordingRuntime(ChainRuntime delegate) {
            this.delegate = delegate;
        }

        @Override
        public CompiledChain compile(ChainDefinition definition) {
            this.definition = definition;
            return delegate.compile(definition);
        }

        @Override
        public ExecutionResult execute(
                CompiledChain chain,
                Map<String, Object> input,
                ExecutionOptions options
        ) {
            this.options = options;
            return delegate.execute(chain, input, options);
        }
    }

    private static final class ResultRuntime implements ChainRuntime {
        private final ChainRuntime compiler;
        private final ExecutionResult result;
        private ExecutionOptions options;

        private ResultRuntime(ChainRuntime compiler, ExecutionResult result) {
            this.compiler = compiler;
            this.result = result;
        }

        @Override
        public CompiledChain compile(ChainDefinition definition) {
            return compiler.compile(definition);
        }

        @Override
        public ExecutionResult execute(
                CompiledChain chain,
                Map<String, Object> input,
                ExecutionOptions options
        ) {
            this.options = options;
            return result;
        }
    }
}
