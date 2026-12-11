/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.observability;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OperationalMetricsTest {

    @Test
    void backlogSamplingFailuresAreVisibleAndRecoverWithoutBecomingZero() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        OperationalMetrics metrics = new OperationalMetrics(registry);
        AtomicBoolean unavailable = new AtomicBoolean(true);
        LongSupplier count = () -> {
            if (unavailable.get()) throw new IllegalStateException("query unavailable");
            return 0;
        };
        metrics.bindExecutionJobBacklog(count, count);
        metrics.bindCallbackDeliveryBacklog(count, count, count);
        String[] gauges = {"yicore.execution.jobs.due", "yicore.execution.jobs.expired_leases",
                "yicore.callback.delivery.due", "yicore.callback.delivery.expired_leases",
                "yicore.callback.delivery.dead_letters"};

        for (String name : gauges) {
            assertTrue(Double.isNaN(registry.get(name).gauge().value()), name);
        }
        assertEquals(5, registry.get("yicore.telemetry.failures").counter().count());

        unavailable.set(false);
        for (String name : gauges) {
            assertEquals(0, registry.get(name).gauge().value(), name);
        }
        assertEquals(5, registry.get("yicore.telemetry.failures").counter().count());
    }

    @Test
    void samplingFailureWarningsAreRateLimitedAndExcludeQueryDetails() {
        Logger logger = (Logger) LoggerFactory.getLogger(OperationalMetrics.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            SimpleMeterRegistry registry = new SimpleMeterRegistry();
            OperationalMetrics metrics = new OperationalMetrics(registry);
            metrics.bindCallbackDeliveryBacklog(() -> {
                throw new IllegalStateException("synthetic-sensitive-query");
            }, () -> 0L, () -> 0L);

            assertTrue(Double.isNaN(registry.get("yicore.callback.delivery.due").gauge().value()));
            assertTrue(Double.isNaN(registry.get("yicore.callback.delivery.due").gauge().value()));

            assertEquals(2, registry.get("yicore.telemetry.failures").counter().count());
            assertEquals(1, appender.list.size());
            ILoggingEvent warning = appender.list.getFirst();
            assertTrue(warning.getFormattedMessage().contains("yicore.callback.delivery.due"));
            assertTrue(!warning.getFormattedMessage().contains("synthetic-sensitive-query"));
            assertNull(warning.getThrowableProxy());
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    void exposesTelemetryRegistrationFailuresWithoutThrowingToBusinessCallers() {
        AtomicBoolean fail = new AtomicBoolean();
        SimpleMeterRegistry registry = new SimpleMeterRegistry() {
            @Override
            public Counter counter(String name, String... tags) {
                if (fail.get() && name.equals("yicore.execution.jobs")) {
                    throw new IllegalStateException("registry unavailable");
                }
                return super.counter(name, tags);
            }
        };
        OperationalMetrics metrics = new OperationalMetrics(registry);

        fail.set(true);
        metrics.recordExecutionJobs("accepted", 1);

        assertEquals(1, registry.get("yicore.telemetry.failures").counter().count());
    }

    @Test
    void recordsDataRetentionBatchLimitWithBoundedDatasetTags() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        OperationalMetrics metrics = new OperationalMetrics(registry);

        metrics.recordDataRetentionBatchLimit("exec_step");
        metrics.recordDataRetentionBatchLimit("exec_step");
        metrics.recordDataRetentionBatchLimit("execution_job");
        metrics.recordDataRetentionBatchLimit("callback_delivery");
        metrics.recordDataRetentionBatchLimit("exec_log");
        metrics.recordDataRetentionBatchLimit("caller-controlled");

        assertEquals(2, registry.get("yicore.data.retention.batch.limit")
                .tag("dataset", "exec_step").counter().count());
        for (String dataset : new String[]{"execution_job", "callback_delivery", "exec_log", "unknown"}) {
            assertEquals(1, registry.get("yicore.data.retention.batch.limit")
                    .tag("dataset", dataset).counter().count());
        }
        assertNull(registry.find("yicore.data.retention.batch.limit")
                .tag("dataset", "caller-controlled").counter());
    }

    @Test
    void idleInstanceExportsExecutionJobsCounterWithoutAnyAcceptedJobs() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        OperationalMetrics metrics = new OperationalMetrics(registry);

        metrics.recordExecutionJobs("accepted", 0);

        assertEquals(0, registry.get("yicore.execution.jobs")
                .tag("outcome", "accepted").counter().count());
        assertNull(registry.find("yicore.execution.jobs")
                .tag("outcome", "claim_failed").counter());
    }

    @Test
    void recordsDataRetentionMetricsWithBoundedTags() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        OperationalMetrics metrics = new OperationalMetrics(registry);
        AtomicReference<Instant> oldest = new AtomicReference<>(
                Instant.parse("2026-01-02T03:04:05Z"));

        metrics.bindDataRetentionOldest("exec_step", "hot", oldest::get);
        metrics.recordDataRetentionRows("exec_step", "archive", 4);
        metrics.recordDataRetentionRows("exec_step", "cleanup", 4);
        metrics.recordDataRetentionFailure("exec_step");
        metrics.recordDataRetentionRows("caller-controlled", "bad-op", 1);

        assertEquals(4, registry.get("yicore.data.retention.rows")
                .tags("dataset", "exec_step", "operation", "archive")
                .counter().count());
        assertEquals(1, registry.get("yicore.data.retention.failures")
                .tag("dataset", "exec_step").counter().count());
        assertEquals(oldest.get().getEpochSecond(), registry.get(
                "yicore.data.retention.oldest.timestamp")
                .tags("dataset", "exec_step", "tier", "hot")
                .gauge().value());
        assertEquals(1, registry.get("yicore.data.retention.rows")
                .tags("dataset", "unknown", "operation", "unknown")
                .counter().count());

        oldest.set(null);
        assertTrue(Double.isNaN(registry.get("yicore.data.retention.oldest.timestamp")
                .tags("dataset", "exec_step", "tier", "hot")
                .gauge().value()));
    }

    @Test
    void recordsBoundedDurableJobOutcomesAndBacklog() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        OperationalMetrics metrics = new OperationalMetrics(registry);
        AtomicLong due = new AtomicLong(4);
        AtomicLong expired = new AtomicLong(2);

        metrics.bindExecutionJobBacklog(due::get, expired::get);
        metrics.recordExecutionJobs("accepted", 1);
        metrics.recordExecutionJobs("claimed", 1);
        metrics.recordExecutionJobs("recovered", 2);
        metrics.recordExecutionJobs("retried", 1);
        metrics.recordExecutionJobs("dead_lettered", 1);
        metrics.recordExecutionJobs("cancelled", 1);
        metrics.recordExecutionJobs("succeeded", 1);
        metrics.recordExecutionJobs("failed", 1);
        metrics.recordExecutionJobs("indeterminate", 1);
        metrics.recordExecutionJobs("consumer-controlled-value", 1);

        assertEquals(1, registry.get("yicore.execution.jobs")
                .tag("outcome", "accepted").counter().count());
        assertEquals(2, registry.get("yicore.execution.jobs")
                .tag("outcome", "recovered").counter().count());
        assertEquals(1, registry.get("yicore.execution.jobs")
                .tag("outcome", "dead_lettered").counter().count());
        assertEquals(1, registry.get("yicore.execution.jobs")
                .tag("outcome", "succeeded").counter().count());
        assertEquals(1, registry.get("yicore.execution.jobs")
                .tag("outcome", "failed").counter().count());
        assertEquals(1, registry.get("yicore.execution.jobs")
                .tag("outcome", "indeterminate").counter().count());
        assertEquals(1, registry.get("yicore.execution.jobs")
                .tag("outcome", "unknown").counter().count());
        assertEquals(4, registry.get("yicore.execution.jobs.due").gauge().value());
        assertEquals(2, registry.get("yicore.execution.jobs.expired_leases").gauge().value());

        due.set(7);
        expired.set(3);
        assertEquals(7, registry.get("yicore.execution.jobs.due").gauge().value());
        assertEquals(3, registry.get("yicore.execution.jobs.expired_leases").gauge().value());
    }

    @Test
    void recordsBoundedOperationalOutcomesAndDurations() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        OperationalMetrics metrics = new OperationalMetrics(registry);

        metrics.recordCallbackAttempt("success", TimeUnit.MILLISECONDS.toNanos(12));
        metrics.recordCallbackDelivery("failed", TimeUnit.MILLISECONDS.toNanos(25));
        metrics.recordCallbackDelivery("rejected", TimeUnit.MILLISECONDS.toNanos(1));
        metrics.recordExecutionRejected();
        metrics.recordRegistryReconciliation("listener", "failed", TimeUnit.MILLISECONDS.toNanos(30));
        metrics.recordPublication("publish", "success", TimeUnit.MILLISECONDS.toNanos(40));

        assertEquals(1, registry.get("yicore.callback.attempts")
                .tag("outcome", "success").counter().count());
        assertEquals(1, registry.get("yicore.callback.deliveries")
                .tag("outcome", "failed").counter().count());
        assertEquals(1, registry.get("yicore.callback.deliveries")
                .tag("outcome", "unknown").counter().count());
        assertNull(registry.find("yicore.callback.deliveries")
                .tag("outcome", "rejected").counter());
        assertEquals(1, registry.get("yicore.execution.rejections").counter().count());
        assertEquals(1, registry.get("yicore.registry.reconciliations")
                .tags("trigger", "listener", "outcome", "failed").counter().count());
        assertEquals(1, registry.get("yicore.chain.publications")
                .tags("operation", "publish", "outcome", "success").counter().count());
        assertTrue(registry.get("yicore.callback.attempt.duration")
                .tag("outcome", "success").timer().totalTime(TimeUnit.MILLISECONDS) >= 12);
        assertTrue(registry.get("yicore.registry.reconciliation.duration")
                .tags("trigger", "listener", "outcome", "failed")
                .timer().totalTime(TimeUnit.MILLISECONDS) >= 30);
        assertTrue(registry.get("yicore.chain.publication.duration")
                .tags("operation", "publish", "outcome", "success")
                .timer().totalTime(TimeUnit.MILLISECONDS) >= 40);
    }

    @Test
    void recordsOutboundHttpWithBoundedTags() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        OperationalMetrics metrics = new OperationalMetrics(registry);

        metrics.recordOutboundHttp(
                "http_data_source", "response", 204,
                TimeUnit.MILLISECONDS.toNanos(1));
        metrics.recordOutboundHttp(
                "caller-purpose", "caller-outcome", 799,
                TimeUnit.MILLISECONDS.toNanos(2));

        assertEquals(1, registry.get("yicore.outbound.http.requests")
                .tags("purpose", "http_data_source", "outcome", "response",
                        "status_class", "2xx")
                .counter().count());
        assertEquals(1, registry.get("yicore.outbound.http.requests")
                .tags("purpose", "unknown", "outcome", "unknown",
                        "status_class", "none")
                .counter().count());
        assertNull(registry.find("yicore.outbound.http.requests")
                .tag("purpose", "caller-purpose").counter());
        assertTrue(registry.get("yicore.outbound.http.duration")
                .tags("purpose", "http_data_source", "outcome", "response",
                        "status_class", "2xx")
                .timer().totalTime(TimeUnit.MILLISECONDS) >= 1);
    }

    @Test
    void recordsBoundedCallbackDeliveryLifecycleAndBacklog() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        OperationalMetrics metrics = new OperationalMetrics(registry);
        AtomicLong due = new AtomicLong(4);
        AtomicLong expired = new AtomicLong(2);
        AtomicLong dead = new AtomicLong(3);

        metrics.bindCallbackDeliveryBacklog(due::get, expired::get, dead::get);
        metrics.recordCallbackDeliveryJob("sync", "accepted", 1);
        metrics.recordCallbackDeliveryJob("async", "dead_lettered", 2);
        metrics.recordCallbackDeliveryJob("caller-source", "caller-outcome", 1);

        assertEquals(1, registry.get("yicore.callback.delivery.jobs")
                .tags("source", "sync", "outcome", "accepted")
                .counter().count());
        assertEquals(2, registry.get("yicore.callback.delivery.jobs")
                .tags("source", "async", "outcome", "dead_lettered")
                .counter().count());
        assertEquals(1, registry.get("yicore.callback.delivery.jobs")
                .tags("source", "unknown", "outcome", "unknown")
                .counter().count());
        assertEquals(4, registry.get("yicore.callback.delivery.due").gauge().value());
        assertEquals(2, registry.get("yicore.callback.delivery.expired_leases")
                .gauge().value());
        assertEquals(3, registry.get("yicore.callback.delivery.dead_letters")
                .gauge().value());

        due.set(7);
        expired.set(5);
        dead.set(6);
        assertEquals(7, registry.get("yicore.callback.delivery.due").gauge().value());
        assertEquals(5, registry.get("yicore.callback.delivery.expired_leases")
                .gauge().value());
        assertEquals(6, registry.get("yicore.callback.delivery.dead_letters")
                .gauge().value());
    }
}
