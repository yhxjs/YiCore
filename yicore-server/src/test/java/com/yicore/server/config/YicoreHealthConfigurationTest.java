/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.config;

import com.yicore.common.job.LocalCronJobScheduler;
import com.yicore.common.job.NoOpJobScheduler;
import com.yicore.engine.job.JobTriggerStartupLoader;
import com.yicore.engine.runtime.config.RuntimePlatformProperties;
import com.yicore.engine.runtime.registry.RuntimeRegistryCoordinator;
import com.yicore.script.host.ScriptHostExecutor;
import org.redisson.api.Node;
import org.redisson.api.NodesGroup;
import org.redisson.api.RedissonClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class YicoreHealthConfigurationTest {

    private final YicoreHealthConfiguration configuration = new YicoreHealthConfiguration();

    @Test
    void registryReadinessTracksRuntimeState() {
        RuntimePlatformProperties enabled = new RuntimePlatformProperties();
        RuntimeRegistryCoordinator registry = mock(RuntimeRegistryCoordinator.class);
        when(registry.readiness()).thenReturn(false, true);

        assertThat(configuration.registryHealthIndicator(
                enabled, provider(registry)).health().getStatus()).isEqualTo(Status.DOWN);
        assertThat(configuration.registryHealthIndicator(
                enabled, provider(registry)).health().getStatus()).isEqualTo(Status.UP);

        RuntimePlatformProperties disabled = new RuntimePlatformProperties();
        disabled.setEnabled(false);
        Health health = configuration.registryHealthIndicator(
                disabled, provider(null)).health();
        assertThat(health.getStatus()).isEqualTo(Status.UP);
        assertThat(health.getDetails()).containsEntry("enabled", false);
    }

    @Test
    void schedulerReadinessRejectsAClosedLocalScheduler() {
        LocalCronJobScheduler scheduler = new LocalCronJobScheduler(spec -> {
        });
        JobTriggerStartupLoader loader = mock(JobTriggerStartupLoader.class);
        when(loader.isLocalReady()).thenReturn(true);
        when(loader.localLoadStatus())
                .thenReturn(JobTriggerStartupLoader.LocalLoadStatus.READY);
        try {
            assertThat(configuration.schedulerHealthIndicator(
                    provider(scheduler), provider(loader)).health().getStatus())
                    .isEqualTo(Status.UP);
            scheduler.shutdown();
            assertThat(configuration.schedulerHealthIndicator(
                    provider(scheduler), provider(loader)).health().getStatus())
                    .isEqualTo(Status.DOWN);
            assertThat(configuration.schedulerHealthIndicator(
                    provider(new NoOpJobScheduler()), provider(null)).health().getStatus())
                    .isEqualTo(Status.UP);
        } finally {
            scheduler.shutdown();
        }
    }

    @Test
    void localSchedulerReadinessTracksStartupLoadRecovery() {
        LocalCronJobScheduler scheduler = new LocalCronJobScheduler(spec -> {
        });
        JobTriggerStartupLoader loader = mock(JobTriggerStartupLoader.class);
        when(loader.isLocalReady()).thenReturn(false, true);
        when(loader.localFailureCount()).thenReturn(1);
        when(loader.localLoadStatus())
                .thenReturn(JobTriggerStartupLoader.LocalLoadStatus.FAILED)
                .thenReturn(JobTriggerStartupLoader.LocalLoadStatus.READY);
        try {
            Health failed = configuration.schedulerHealthIndicator(
                    provider(scheduler), provider(loader)).health();
            Health recovered = configuration.schedulerHealthIndicator(
                    provider(scheduler), provider(loader)).health();

            assertThat(failed.getStatus()).isEqualTo(Status.DOWN);
            assertThat(failed.getDetails()).containsEntry("loadStatus", "failed")
                    .containsEntry("loadFailures", 1);
            assertThat(recovered.getStatus()).isEqualTo(Status.UP);
            assertThat(recovered.getDetails()).containsEntry("loadStatus", "ready");
        } finally {
            scheduler.shutdown();
        }
    }

    @Test
    void workerReadinessRequiresLivePoolsOnlyWhenRuntimeIsEnabled() {
        RuntimePlatformProperties enabled = new RuntimePlatformProperties();
        ScriptHostExecutor host = mock(ScriptHostExecutor.class);
        when(host.isReady()).thenReturn(false, true);

        assertThat(configuration.workerHealthIndicator(
                enabled, provider(host)).health().getStatus()).isEqualTo(Status.DOWN);
        assertThat(configuration.workerHealthIndicator(
                enabled, provider(host)).health().getStatus()).isEqualTo(Status.UP);

        RuntimePlatformProperties disabled = new RuntimePlatformProperties();
        disabled.setEnabled(false);
        assertThat(configuration.workerHealthIndicator(
                disabled, provider(null)).health().getStatus()).isEqualTo(Status.UP);
    }

    @Test
    void redisReadinessTracksEnabledClientAvailability() {
        RedissonClient client = mock(RedissonClient.class);
        NodesGroup<Node> nodes = mock(NodesGroup.class);
        when(client.getNodesGroup()).thenReturn(nodes);
        when(nodes.pingAll()).thenReturn(false, true);

        assertThat(configuration.redisHealthIndicator(true, provider(client)).health().getStatus())
                .isEqualTo(Status.DOWN);
        assertThat(configuration.redisHealthIndicator(true, provider(client)).health().getStatus())
                .isEqualTo(Status.UP);
        when(nodes.pingAll()).thenThrow(new IllegalStateException("redis down"));
        Health failed = configuration.redisHealthIndicator(true, provider(client)).health();
        assertThat(failed.getStatus()).isEqualTo(Status.DOWN);
        assertThat(failed.getDetails()).containsEntry("reason", "unavailable");
        assertThat(configuration.redisHealthIndicator(true, provider(null)).health().getStatus())
                .isEqualTo(Status.DOWN);
        Health disabled = configuration.redisHealthIndicator(false, provider(null)).health();
        assertThat(disabled.getStatus()).isEqualTo(Status.UP);
        assertThat(disabled.getDetails()).containsEntry("enabled", false);
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }
}
