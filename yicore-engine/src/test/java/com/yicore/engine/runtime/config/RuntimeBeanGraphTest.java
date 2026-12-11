/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.config.EngineAutoConfiguration;
import com.yicore.engine.mapper.YcExecLogMapper;
import com.yicore.engine.mapper.YcExecStepMapper;
import com.yicore.engine.runtime.registry.DatabaseChainDefinitionResolver;
import com.yicore.engine.runtime.registry.InMemoryScriptSourceRegistry;
import com.yicore.engine.runtime.registry.PublishedArtifactLoader;
import com.yicore.engine.runtime.registry.RuntimeRegistryCoordinator;
import com.yicore.engine.runtime.registry.ScriptSourceRegistry;
import com.yicore.engine.script.ScriptHostValidationAdapter;
import com.yicore.engine.script.ScriptValidationPort;
import com.yicore.engine.support.ClasspathWorkerLauncher;
import com.yicore.engine.trace.ExecutionFinalizationCommand;
import com.yicore.engine.trace.ExecutionFinalizationQueue;
import com.yicore.engine.trace.DatabaseTraceSink;
import com.yicore.engine.trace.TraceStatus;
import com.yicore.engine.trace.TraceWorkspaceProperties;
import com.yicore.runtime.compile.ChainDefinitionResolver;
import com.yicore.runtime.compile.RuntimeCompiler;
import com.yicore.runtime.component.ComponentContract;
import com.yicore.runtime.component.ComponentKind;
import com.yicore.runtime.component.ComponentRequest;
import com.yicore.runtime.component.ComponentResult;
import com.yicore.runtime.component.RuntimeComponent;
import com.yicore.runtime.component.VoidResult;
import com.yicore.runtime.context.ContextMergeStrategyRegistry;
import com.yicore.runtime.execute.ChainRuntime;
import com.yicore.runtime.execute.TreeChainRuntime;
import com.yicore.runtime.registry.InMemoryChainRegistry;
import com.yicore.script.api.launch.WorkerLauncher;
import com.yicore.script.host.ScriptHostExecutor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;

import java.lang.reflect.Field;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RuntimeBeanGraphTest {
    @TempDir
    Path tempRoot;

    @Test
    void componentScanCreatesExactlyOneDatabaseTraceSink() {
        try (AnnotationConfigApplicationContext context =
                     new AnnotationConfigApplicationContext(TraceSinkComponentSlice.class)) {
            assertSingleBean(context, DatabaseTraceSink.class);
        }
    }

    @Test
    void productionRuntimeSliceHasUniqueBeans() throws Exception {
        try (AnnotationConfigApplicationContext context = productionRuntimeContext(tempRoot)) {
            assertSingleBean(context, InMemoryChainRegistry.class);
            assertSingleBean(context, ScriptSourceRegistry.class);
            assertSingleBean(context, ScriptHostExecutor.class);
            assertSingleBean(context, ScriptValidationPort.class);
            assertSingleBean(context, ChainRuntime.class);
            assertSingleBean(context, ContextMergeStrategyRegistry.class);

            assertTrue(context.getBean(ScriptSourceRegistry.class)
                    instanceof InMemoryScriptSourceRegistry);
            assertTrue(context.getBean(ScriptValidationPort.class)
                    instanceof ScriptHostValidationAdapter);
            assertTrue(context.getBean(ChainRuntime.class) instanceof TreeChainRuntime);
            assertTrue(context.getBean(ChainDefinitionResolver.class)
                    instanceof DatabaseChainDefinitionResolver);
            assertTrue(context.getBean(ChainDefinitionResolver.class)
                    == context.getBean(DatabaseChainDefinitionResolver.class));

            RuntimeCompiler compiler = context.getBean(RuntimeCompiler.class);
            TreeChainRuntime runtime = context.getBean(TreeChainRuntime.class);
            ContextMergeStrategyRegistry mergeStrategies =
                    context.getBean(ContextMergeStrategyRegistry.class);
            assertTrue(field(compiler, "mergeStrategies") == mergeStrategies);
            assertTrue(field(runtime, "mergeStrategies") == mergeStrategies);
        }
    }

    @Test
    void productionFinalizationQueueRetriesThroughTraceIdMapperUpdate() throws Exception {
        YcExecLogMapper logs = mock(YcExecLogMapper.class);
        Instant completedAt = Instant.now();
        when(logs.finalizeExecution(
                eq("trace-1"), eq(true), eq((String) null), eq("{}"),
                eq(9L), eq("COMPLETE"), eq(completedAt))).thenReturn(1);
        ExecutionFinalizationQueue queue =
                new EngineAutoConfiguration().executionFinalizationQueue(
                        logs, tempRoot.resolve("finalization").toString());
        ExecutionFinalizationCommand command = new ExecutionFinalizationCommand(
                "trace-1", true, null, "{}", 9L,
                TraceStatus.COMPLETE, completedAt, null);

        assertTrue(queue.enqueue(command));
        assertTrue(queue.retryPending() == 1);
        verify(logs).finalizeExecution(
                "trace-1", true, null, "{}", 9L, "COMPLETE", completedAt);
        assertNotNull(ExecutionFinalizationQueue.class.getMethod("retryPending")
                .getAnnotation(Scheduled.class));
    }

    @Test
    void productionFinalizerAcknowledgesResultAlreadyWrittenBeforeRestart() {
        YcExecLogMapper logs = mock(YcExecLogMapper.class);
        Instant completedAt = Instant.now();
        ExecutionFinalizationCommand command = new ExecutionFinalizationCommand(
                "trace-already-done", true, null, "{}", 9L,
                TraceStatus.COMPLETE, completedAt, null);
        com.yicore.engine.domain.po.YcExecLog existing = new com.yicore.engine.domain.po.YcExecLog();
        existing.setSuccess(1);
        existing.setResponseJson("{}");
        existing.setLastEventSequence(9L);
        existing.setTraceStatus("COMPLETE");
        when(logs.selectByExecutionIdentity(null, command.traceId())).thenReturn(existing);
        ExecutionFinalizationQueue queue = new EngineAutoConfiguration().executionFinalizationQueue(
                logs, tempRoot.resolve("already-done").toString());

        assertTrue(queue.enqueue(command));
        assertTrue(queue.retryPending() == 1);
        verify(logs).selectByExecutionIdentity(null, command.traceId());
        ExecutionFinalizationQueue restarted = new EngineAutoConfiguration().executionFinalizationQueue(
                logs, tempRoot.resolve("already-done").toString());
        assertTrue(restarted.size() == 0);
    }

    @Test
    void productionRegistryListenerSubscribesWhenBeanIsInitialized() throws Exception {
        Bean bean = EngineAutoConfiguration.class
                .getMethod("registryClusterSyncListener",
                        com.yicore.engine.cluster.RegistryClusterSyncProperties.class,
                        com.yicore.engine.cluster.RegistryInstanceId.class,
                        com.yicore.engine.runtime.registry.RuntimeRegistryReconciler.class,
                        org.springframework.beans.factory.ObjectProvider.class)
                .getAnnotation(Bean.class);

        assertNotNull(bean);
        assertTrue(java.util.Arrays.asList(bean.initMethod()).contains("subscribe"));
    }

    private static AnnotationConfigApplicationContext productionRuntimeContext(Path tempRoot) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        registerComponent(context, "varAssign");
        registerComponent(context, "conditionJudge");
        registerComponent(context, "actionTrigger");
        context.registerBean(RuntimePlatformProperties.class, () -> {
            RuntimePlatformProperties properties = new RuntimePlatformProperties();
            properties.setWorkerMode("CONTAINER");
            return properties;
        });
        context.registerBean(WorkerLauncher.class, () -> new ClasspathWorkerLauncher(tempRoot));
        context.registerBean(PublishedArtifactLoader.class, () -> mock(PublishedArtifactLoader.class));
        context.register(RuntimeComponentConfiguration.class, ProductionRuntimeBeanSlice.class);
        context.refresh();
        return context;
    }

    private static void registerComponent(
            AnnotationConfigApplicationContext context,
            String code
    ) {
        ComponentKind kind = code.equals("conditionJudge")
                ? ComponentKind.CONDITION
                : ComponentKind.ACTION;
        context.registerBean(code, RuntimeComponent.class, () -> component(code, kind));
    }

    private static RuntimeComponent component(String code, ComponentKind kind) {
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
                return new ComponentContract(Set.of(), Set.of(), Map.of());
            }

            @Override
            public ComponentResult execute(ComponentRequest request) {
                return VoidResult.INSTANCE;
            }
        };
    }

    private static void assertSingleBean(
            AnnotationConfigApplicationContext context,
            Class<?> type
    ) {
        assertTrue(context.getBeansOfType(type).size() == 1,
                () -> type.getSimpleName() + " must have exactly one bean");
    }

    private static Object field(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    @Configuration(proxyBeanMethods = false)
    @ComponentScan(
            basePackageClasses = DatabaseTraceSink.class,
            useDefaultFilters = false,
            includeFilters = @ComponentScan.Filter(
                    type = FilterType.ASSIGNABLE_TYPE,
                    classes = DatabaseTraceSink.class))
    static class TraceSinkComponentSlice {
        @Bean
        YcExecStepMapper ycExecStepMapper() {
            return mock(YcExecStepMapper.class);
        }

        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }

        @Bean
        TraceWorkspaceProperties traceWorkspaceProperties() {
            return new TraceWorkspaceProperties();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class ProductionRuntimeBeanSlice {
        private final EngineAutoConfiguration production = new EngineAutoConfiguration();

        @Bean
        ScriptSourceRegistry scriptSourceRegistry() {
            return production.scriptSourceRegistry();
        }

        @Bean
        InMemoryChainRegistry inMemoryChainRegistry() {
            return production.inMemoryChainRegistry();
        }

        @Bean(destroyMethod = "close")
        ScriptHostExecutor scriptHostExecutor(
                RuntimePlatformProperties properties,
                ScriptSourceRegistry scripts,
                ObjectProvider<WorkerLauncher> containerLauncher
        ) {
            return production.scriptHostExecutor(properties, scripts, containerLauncher);
        }

        @Bean
        DatabaseChainDefinitionResolver databaseChainDefinitionResolver(
                PublishedArtifactLoader artifacts
        ) {
            return production.databaseChainDefinitionResolver(artifacts,
                    org.mockito.Mockito.mock(com.yicore.engine.component.ComponentArtifactRepository.class));
        }

        @Bean
        RuntimeRegistryCoordinator runtimeRegistryCoordinator(
                ScriptSourceRegistry scripts,
                InMemoryChainRegistry chains
        ) {
            return production.runtimeRegistryCoordinator(scripts, chains);
        }

        @Bean
        ScriptValidationPort scriptValidationPort(ScriptHostExecutor host) {
            return production.scriptValidationPort(host);
        }
    }
}
