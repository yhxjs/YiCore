/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.config;

import com.yicore.engine.mapper.YcCallbackDeliveryMapper;
import com.yicore.engine.mapper.YcExecutionJobMapper;
import com.yicore.engine.observability.OperationalMetrics;
import com.yicore.script.host.ScriptHostExecutor;
import com.yicore.script.host.pool.WorkerPoolStats;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Instant;
import java.util.function.ToDoubleFunction;

/** Operational meters exported by the OpenTelemetry Micrometer bridge. */
@Configuration(proxyBeanMethods = false)
public class YicoreTelemetryConfiguration {

    @Bean
    public OperationalMetrics operationalMetrics(
            MeterRegistry registry,
            YcExecutionJobMapper executionJobs,
            YcCallbackDeliveryMapper callbackDeliveries) {
        OperationalMetrics metrics = new OperationalMetrics(registry);
        metrics.bindExecutionJobBacklog(
                () -> executionJobs.countDue(Instant.now()),
                () -> executionJobs.countExpiredLeases(Instant.now()));
        metrics.bindCallbackDeliveryBacklog(
                () -> callbackDeliveries.countDue(Instant.now()),
                () -> callbackDeliveries.countExpiredLeases(Instant.now()),
                callbackDeliveries::countDeadLetters);
        return metrics;
    }

    @Bean
    public MeterBinder workerPoolMetrics(ObjectProvider<ScriptHostExecutor> hostProvider) {
        return registry -> {
            for (String language : new String[]{"groovy", "js"}) {
                bindWorkerGauge(registry, hostProvider, language,
                        "yicore.worker.pool.workers", WorkerPoolStats::workers);
                bindWorkerGauge(registry, hostProvider, language,
                        "yicore.worker.pool.idle", WorkerPoolStats::idle);
                bindWorkerGauge(registry, hostProvider, language,
                        "yicore.worker.pool.busy", WorkerPoolStats::busy);
                bindWorkerGauge(registry, hostProvider, language,
                        "yicore.worker.pool.waiting", WorkerPoolStats::waiting);
            }
        };
    }

    private static void bindWorkerGauge(
            MeterRegistry registry,
            ObjectProvider<ScriptHostExecutor> hostProvider,
            String language,
            String name,
            ToDoubleFunction<WorkerPoolStats> value) {
        Gauge.builder(name, hostProvider, provider -> value.applyAsDouble(stats(provider, language)))
                .tag("language", language)
                .strongReference(true)
                .register(registry);
    }

    private static WorkerPoolStats stats(
            ObjectProvider<ScriptHostExecutor> provider, String language) {
        ScriptHostExecutor host = provider.getIfAvailable();
        return host == null ? WorkerPoolStats.EMPTY : host.workerPoolStats(language);
    }
}
