/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.config;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.yicore.engine.cluster.RegistryClusterSyncProperties;
import com.yicore.engine.cluster.RegistryInstanceId;
import com.yicore.engine.datasource.security.DataSourceConfigCipher;
import com.yicore.engine.datasource.security.DataSourceSecurityProperties;
import com.yicore.engine.execute.ExecutionProperties;
import com.yicore.engine.interaction.config.InteractionProperties;
import com.yicore.engine.interaction.crypto.InteractionMasterKeyCipher;
import com.yicore.engine.job.JobTriggerSyncProperties;
import com.yicore.engine.mapper.YcChainMapper;
import com.yicore.engine.mapper.YcChainVersionMapper;
import com.yicore.engine.mapper.YcExecLogMapper;
import com.yicore.engine.domain.po.YcExecLog;
import com.yicore.engine.mapper.YcScriptMapper;
import com.yicore.engine.mapper.YcScriptVersionMapper;
import com.yicore.engine.observability.OperationalMetrics;
import com.yicore.engine.retention.ArchivePartitionMaintenanceWorker;
import com.yicore.engine.retention.DataRetentionProperties;
import com.yicore.engine.cluster.RegistryClusterSyncPublisher;
import com.yicore.engine.cluster.RegistryClusterSyncListener;
import com.yicore.engine.cluster.RegistrySyncRedisBridge;
import com.yicore.engine.runtime.registry.DatabaseChainDefinitionResolver;
import com.yicore.engine.runtime.registry.InMemoryScriptSourceRegistry;
import com.yicore.engine.runtime.registry.PublishedArtifactLoader;
import com.yicore.engine.runtime.registry.PublishedReferenceClosureBuilder;
import com.yicore.engine.runtime.registry.PublishedRootEligibility;
import com.yicore.engine.runtime.registry.RuntimeRegistryCoordinator;
import com.yicore.engine.runtime.registry.RuntimeRegistryReconciler;
import com.yicore.engine.runtime.registry.RuntimeRegistryStartupLoader;
import com.yicore.engine.runtime.registry.ScriptSourceRegistry;
import com.yicore.engine.runtime.config.RuntimePlatformProperties;
import com.yicore.engine.trace.ExecutionFinalizationQueue;
import com.yicore.engine.trace.ExecutionFinalizationJournal;
import com.yicore.engine.trace.TraceWorkspaceProperties;
import com.yicore.runtime.registry.InMemoryChainRegistry;
import com.yicore.runtime.compile.RuntimeCompiler;
import com.yicore.script.api.launch.WorkerLauncher;
import com.yicore.script.host.ScriptHostFactory;
import com.yicore.script.host.ScriptHostExecutor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Objects;
import java.util.Optional;

/** Neutral engine entry point for the Runtime-backed platform assembly. */
@AutoConfiguration
@ComponentScan("com.yicore.engine")
@EnableScheduling
@EnableConfigurationProperties({
        RegistryClusterSyncProperties.class,
        ExecutionProperties.class,
        DataRetentionProperties.class,
        DataSourceSecurityProperties.class,
        InteractionProperties.class,
        JobTriggerSyncProperties.class,
        RuntimePlatformProperties.class,
        TraceWorkspaceProperties.class
})
public class EngineAutoConfiguration {

    @Bean
    public ObjectMapper engineObjectMapper() {
        return new ObjectMapper().registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }

    @Bean(name = "taskScheduler")
    @ConditionalOnMissingBean(name = "taskScheduler")
    public ThreadPoolTaskScheduler taskScheduler(ExecutionProperties executionProperties) {
        return scheduler(
                Math.max(1, executionProperties.getSchedulerPoolSize()), "yicore-scheduler-");
    }

    @Bean(name = "ycArchiveTaskScheduler")
    @ConditionalOnMissingBean(name = "ycArchiveTaskScheduler")
    public ThreadPoolTaskScheduler archiveTaskScheduler() {
        return scheduler(1, "yicore-archive-");
    }

    @Bean
    @ConditionalOnProperty(
            prefix = "yicore.data-retention",
            name = "enabled",
            havingValue = "true",
            matchIfMissing = true)
    public ArchivePartitionMaintenanceWorker archivePartitionMaintenanceWorker(
            JdbcTemplate jdbcTemplate, DataRetentionProperties properties) {
        return new ArchivePartitionMaintenanceWorker(jdbcTemplate, properties, Clock.systemUTC());
    }

    @Bean
    @ConditionalOnMissingBean(MybatisPlusInterceptor.class)
    public MybatisPlusInterceptor mybatisPlusInterceptor() {
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        interceptor.addInnerInterceptor(new PaginationInnerInterceptor(DbType.MYSQL));
        return interceptor;
    }

    @Bean
    public InteractionMasterKeyCipher interactionMasterKeyCipher(InteractionProperties properties) {
        InteractionMasterKeyCipher cipher = new InteractionMasterKeyCipher(properties.getMasterKey());
        if (!cipher.isConfigured()) {
            // fail-late 是刻意设计（保持无该密钥的部署可启动），但必须在启动期给出可检索的告警，
            // 否则第一条异步执行/回调报 503 时才暴露根因。
            org.slf4j.LoggerFactory.getLogger(EngineAutoConfiguration.class)
                    .warn("Interaction master key is not configured ({}): async execution payloads, "
                                    + "callback delivery payloads, and interaction key encryption will fail at use time. "
                                    + "Set YICORE_INTERACTION_MASTER_KEY to a Base64-encoded 32-byte key.",
                            cipher.unavailableReason());
        }
        return cipher;
    }

    @Bean
    public DataSourceConfigCipher dataSourceConfigCipher(DataSourceSecurityProperties properties) {
        return new DataSourceConfigCipher(properties.getMasterKey());
    }

    @Bean
    public ExecutionFinalizationQueue executionFinalizationQueue(
            YcExecLogMapper logs,
            @Value("${yicore.execution.finalization-journal-dir:./data/finalization}") String journalDir) {
        return new ExecutionFinalizationQueue(
                1_024, 3, command -> {
                if (logs.finalizeExecution(
                        command.traceId(),
                        command.success(),
                        command.errorCode(),
                        command.responseJson(),
                        command.lastEventSequence(),
                        command.traceStatus().name(),
                        command.completedAt()) == 1) {
                    return true;
                }
                YcExecLog existing = logs.selectByExecutionIdentity(null, command.traceId());
                return existing != null
                        && Objects.equals(existing.getSuccess(), command.success() ? 1 : 0)
                        && Objects.equals(existing.getTraceStatus(), command.traceStatus().name())
                        && Objects.equals(existing.getLastEventSequence(), command.lastEventSequence())
                        && Objects.equals(existing.getResponseJson(), command.responseJson());
                }, Clock.systemUTC(), new ExecutionFinalizationJournal(Path.of(journalDir)));
    }

    @Bean
    public RegistryClusterSyncPublisher registryClusterSyncPublisher(
            RegistryClusterSyncProperties properties,
            RegistryInstanceId instanceId,
            RuntimeRegistryReconciler reconciler,
            ObjectProvider<OperationalMetrics> metricsProvider) {
        OperationalMetrics metrics = metricsProvider.getIfAvailable();
        return new RegistryClusterSyncPublisher(properties, instanceId, new RegistrySyncRedisBridge(),
                () -> reconcile(metrics, "publisher", reconciler::reconcileAuthoritativeState));
    }

    @Bean(initMethod = "subscribe")
    public RegistryClusterSyncListener registryClusterSyncListener(
            RegistryClusterSyncProperties properties,
            RegistryInstanceId instanceId,
            RuntimeRegistryReconciler reconciler,
            ObjectProvider<OperationalMetrics> metricsProvider) {
        OperationalMetrics metrics = metricsProvider.getIfAvailable();
        return new RegistryClusterSyncListener(properties, instanceId,
                () -> reconcile(metrics, "listener", reconciler::reconcileAuthoritativeState),
                new RegistrySyncRedisBridge());
    }

    @Bean
    public ScriptSourceRegistry scriptSourceRegistry() {
        return new InMemoryScriptSourceRegistry();
    }

    @Bean
    public InMemoryChainRegistry inMemoryChainRegistry() {
        return new InMemoryChainRegistry();
    }

    @Bean(destroyMethod = "close")
    public ScriptHostExecutor scriptHostExecutor(
            RuntimePlatformProperties properties,
            ScriptSourceRegistry scripts,
            ObjectProvider<WorkerLauncher> containerLauncher
    ) {
        try {
            Files.createDirectories(properties.getWorkerTempRoot());
        } catch (java.io.IOException failure) {
            throw new IllegalStateException("script worker temp root is unavailable", failure);
        }
        return new ScriptHostFactory().create(
                properties.toScriptHostConfig(),
                scripts,
                Optional.ofNullable(containerLauncher.getIfAvailable())
        );
    }

    @Bean
    public PublishedArtifactLoader publishedArtifactLoader(
            YcChainMapper chainMapper,
            YcChainVersionMapper chainVersionMapper,
            YcScriptMapper scriptMapper,
            YcScriptVersionMapper scriptVersionMapper
    ) {
        return new PublishedArtifactLoader(
                chainMapper, chainVersionMapper, scriptMapper, scriptVersionMapper);
    }

    @Bean
    public DatabaseChainDefinitionResolver databaseChainDefinitionResolver(
            PublishedArtifactLoader artifacts, com.yicore.engine.component.ComponentArtifactRepository components) {
        return new DatabaseChainDefinitionResolver(components);
    }

    @Bean
    public PublishedRootEligibility publishedRootEligibility(YcChainMapper chainMapper) {
        return new PublishedRootEligibility(chainMapper);
    }

    @Bean
    public PublishedReferenceClosureBuilder publishedReferenceClosureBuilder(
            PublishedRootEligibility rootEligibility,
            PublishedArtifactLoader artifacts, com.yicore.engine.component.ComponentArtifactRepository components,
            org.springframework.jdbc.core.JdbcTemplate jdbc) {
        return new PublishedReferenceClosureBuilder(rootEligibility, artifacts, components, jdbc);
    }

    @Bean
    public RuntimeRegistryStartupLoader runtimeRegistryStartupLoader(
            PublishedReferenceClosureBuilder closureBuilder,
            RuntimeCompiler compiler,
            RuntimeRegistryCoordinator coordinator) {
        return new RuntimeRegistryStartupLoader(closureBuilder, compiler, coordinator);
    }

    @Bean
    public RuntimeRegistryReconciler runtimeRegistryReconciler(
            RuntimeRegistryStartupLoader loader,
            PublishedRootEligibility rootEligibility) {
        return new RuntimeRegistryReconciler(loader, rootEligibility);
    }

    @Bean
    public RuntimeRegistryCoordinator runtimeRegistryCoordinator(
            ScriptSourceRegistry scripts,
            InMemoryChainRegistry chains) {
        return new RuntimeRegistryCoordinator(scripts, chains);
    }

    @Bean
    @ConditionalOnBean(ScriptHostExecutor.class)
    public com.yicore.engine.script.ScriptValidationPort scriptValidationPort(
            ScriptHostExecutor host) {
        return new com.yicore.engine.script.ScriptHostValidationAdapter(host);
    }

    private static void reconcile(OperationalMetrics metrics, String trigger, Runnable action) {
        long startedNanos = System.nanoTime();
        try {
            action.run();
            if (metrics != null) {
                metrics.recordRegistryReconciliation(
                        trigger, "success", System.nanoTime() - startedNanos);
            }
        } catch (RuntimeException | Error failure) {
            if (metrics != null) {
                metrics.recordRegistryReconciliation(
                        trigger, "failed", System.nanoTime() - startedNanos);
            }
            throw failure;
        }
    }

    private static ThreadPoolTaskScheduler scheduler(int poolSize, String threadNamePrefix) {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(poolSize);
        scheduler.setThreadNamePrefix(threadNamePrefix);
        return scheduler;
    }
}
