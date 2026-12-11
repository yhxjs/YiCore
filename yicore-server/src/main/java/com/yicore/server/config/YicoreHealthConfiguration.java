/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.config;

import com.yicore.common.job.JobProvider;
import com.yicore.common.job.JobScheduler;
import com.yicore.common.job.LocalCronJobScheduler;
import com.yicore.engine.job.JobTriggerStartupLoader;
import com.yicore.engine.runtime.config.RuntimePlatformProperties;
import com.yicore.engine.runtime.registry.RuntimeRegistryCoordinator;
import com.yicore.script.host.ScriptHostExecutor;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Readiness contributors for the execution plane. */
@Configuration(proxyBeanMethods = false)
public class YicoreHealthConfiguration {

    @Bean
    public HealthIndicator registryHealthIndicator(
            RuntimePlatformProperties runtime,
            ObjectProvider<RuntimeRegistryCoordinator> registryProvider) {
        return () -> {
            if (!runtime.isEnabled()) {
                return Health.up().withDetail("enabled", false).build();
            }
            RuntimeRegistryCoordinator registry = registryProvider.getIfAvailable();
            if (registry == null || !registry.readiness()) {
                return Health.down().withDetail("ready", false).build();
            }
            return Health.up().withDetail("ready", true).build();
        };
    }

    @Bean
    public HealthIndicator schedulerHealthIndicator(
            ObjectProvider<JobScheduler> schedulerProvider,
            ObjectProvider<JobTriggerStartupLoader> startupLoaderProvider) {
        return () -> {
            JobScheduler scheduler = schedulerProvider.getIfAvailable();
            if (scheduler == null) {
                return Health.down().withDetail("reason", "missing").build();
            }
            try {
                JobProvider provider = scheduler.provider();
                boolean running = !(scheduler instanceof LocalCronJobScheduler local)
                        || local.isRunning();
                JobTriggerStartupLoader loader = null;
                boolean loaded = true;
                if (provider == JobProvider.LOCAL) {
                    loader = startupLoaderProvider.getIfAvailable();
                    loaded = loader != null && loader.isLocalReady();
                }
                Health.Builder health = running && loaded ? Health.up() : Health.down();
                health.withDetail("provider", provider == null ? "unknown" : provider.id());
                if (provider == JobProvider.LOCAL) {
                    health.withDetail("loadStatus", loader == null
                                    ? "missing"
                                    : loader.localLoadStatus().name().toLowerCase())
                            .withDetail("loadFailures", loader == null
                                    ? 0 : loader.localFailureCount());
                }
                return health.build();
            } catch (RuntimeException failure) {
                return Health.down().withDetail("reason", "unavailable").build();
            }
        };
    }

    @Bean
    public HealthIndicator workerHealthIndicator(
            RuntimePlatformProperties runtime,
            ObjectProvider<ScriptHostExecutor> hostProvider) {
        return () -> {
            if (!runtime.isEnabled()) {
                return Health.up().withDetail("enabled", false).build();
            }
            ScriptHostExecutor host = hostProvider.getIfAvailable();
            if (host == null || !host.isReady()) {
                return Health.down().withDetail("ready", false).build();
            }
            return Health.up().withDetail("ready", true).build();
        };
    }

    @Bean
    public HealthIndicator redisHealthIndicator(
            @Value("${yicore.redis.enabled:false}") boolean enabled,
            ObjectProvider<RedissonClient> clientProvider) {
        return () -> {
            if (!enabled) {
                return Health.up().withDetail("enabled", false).build();
            }
            RedissonClient client = clientProvider.getIfAvailable();
            if (client == null || client.isShutdown() || client.isShuttingDown()) {
                return Health.down().withDetail("reason", "missing").build();
            }
            try {
                boolean reachable = client.getNodesGroup().pingAll();
                return (reachable ? Health.up() : Health.down())
                        .withDetail("reachable", reachable)
                        .build();
            } catch (RuntimeException failure) {
                return Health.down().withDetail("reason", "unavailable").build();
            }
        };
    }
}
