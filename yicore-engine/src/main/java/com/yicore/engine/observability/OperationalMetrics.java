/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.observability;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.TimeUnit;
import java.util.function.DoubleSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** Low-cardinality operational metrics exported through the configured registry. */
public final class OperationalMetrics {
    private static final Logger log = LoggerFactory.getLogger(OperationalMetrics.class);
    private static final long TELEMETRY_WARNING_INTERVAL_NANOS = TimeUnit.MINUTES.toNanos(1);

    private final MeterRegistry registry;
    private final Counter telemetryFailures;
    private final AtomicLong lastTelemetryWarningNanos = new AtomicLong();

    public OperationalMetrics(MeterRegistry registry) {
        this.registry = Objects.requireNonNull(registry, "registry");
        Counter failures;
        try {
            failures = registry.counter("yicore.telemetry.failures");
        } catch (RuntimeException failure) {
            failures = null;
            log.warn("telemetry failure counter could not be registered", failure);
        }
        this.telemetryFailures = failures;
        safely(() -> registry.counter("yicore.execution.jobs", "outcome", "accepted").increment(0));
    }

    public void bindExecutionJobBacklog(
            LongSupplier dueJobs,
            LongSupplier expiredLeases) {
        Objects.requireNonNull(dueJobs, "dueJobs");
        Objects.requireNonNull(expiredLeases, "expiredLeases");
        safely(() -> {
            Gauge.builder("yicore.execution.jobs.due", dueJobs,
                            source -> readCount("yicore.execution.jobs.due", source))
                    .strongReference(true)
                    .register(registry);
            Gauge.builder("yicore.execution.jobs.expired_leases", expiredLeases,
                            source -> readCount("yicore.execution.jobs.expired_leases", source))
                    .strongReference(true)
                    .register(registry);
        });
    }

    public void bindCallbackDeliveryBacklog(
            LongSupplier dueDeliveries,
            LongSupplier expiredLeases,
            LongSupplier deadLetters) {
        Objects.requireNonNull(dueDeliveries, "dueDeliveries");
        Objects.requireNonNull(expiredLeases, "expiredLeases");
        Objects.requireNonNull(deadLetters, "deadLetters");
        safely(() -> {
            Gauge.builder("yicore.callback.delivery.due", dueDeliveries,
                            source -> readCount("yicore.callback.delivery.due", source))
                    .strongReference(true)
                    .register(registry);
            Gauge.builder("yicore.callback.delivery.expired_leases", expiredLeases,
                            source -> readCount("yicore.callback.delivery.expired_leases", source))
                    .strongReference(true)
                    .register(registry);
            Gauge.builder("yicore.callback.delivery.dead_letters", deadLetters,
                            source -> readCount("yicore.callback.delivery.dead_letters", source))
                    .strongReference(true)
                    .register(registry);
        });
    }

    public void recordDataRetentionRows(String dataset, String operation, long count) {
        if (count <= 0) {
            return;
        }
        String datasetTag = dataRetentionDataset(dataset);
        String operationTag = dataRetentionOperation(operation);
        safely(() -> registry.counter(
                "yicore.data.retention.rows",
                "dataset", datasetTag,
                "operation", operationTag).increment(count));
    }

    public void recordDataRetentionFailure(String dataset) {
        String datasetTag = dataRetentionDataset(dataset);
        safely(() -> registry.counter(
                "yicore.data.retention.failures",
                "dataset", datasetTag).increment());
    }

    public void recordDataRetentionBatchLimit(String dataset) {
        String datasetTag = dataRetentionDataset(dataset);
        safely(() -> registry.counter(
                "yicore.data.retention.batch.limit",
                "dataset", datasetTag).increment());
    }

    public void bindDataRetentionBatchLimit(String dataset) {
        String datasetTag = dataRetentionDataset(dataset);
        safely(() -> registry.counter(
                "yicore.data.retention.batch.limit",
                "dataset", datasetTag).increment(0));
    }

    public void bindDataRetentionHotPolicy(String dataset, DoubleSupplier seconds) {
        Objects.requireNonNull(seconds, "seconds");
        String datasetTag = dataRetentionDataset(dataset);
        safely(() -> Gauge.builder("yicore.data.retention.hot.policy", seconds, DoubleSupplier::getAsDouble)
                .baseUnit("seconds")
                .tag("dataset", datasetTag)
                .tag("tier", "hot")
                .strongReference(true)
                .register(registry));
    }

    public void bindDataRetentionOldest(
            String dataset,
            String tier,
            Supplier<Instant> oldest) {
        Objects.requireNonNull(oldest, "oldest");
        String datasetTag = dataRetentionDataset(dataset);
        String tierTag = dataRetentionTier(tier);
        safely(() -> Gauge.builder(
                        "yicore.data.retention.oldest.timestamp",
                        oldest,
                        OperationalMetrics::readTimestamp)
                .baseUnit("seconds")
                .tag("dataset", datasetTag)
                .tag("tier", tierTag)
                .strongReference(true)
                .register(registry));
    }

    public void recordDataRetentionOldestRefreshFailure(String dataset, String tier) {
        String datasetTag = dataRetentionDataset(dataset);
        String tierTag = dataRetentionTier(tier);
        safely(() -> registry.counter(
                "yicore.data.retention.oldest.refresh.failures",
                "dataset", datasetTag,
                "tier", tierTag).increment());
    }

    public void recordExecutionJobs(String outcome, long count) {
        if (count <= 0) {
            return;
        }
        String tag = executionJobOutcome(outcome);
        safely(() -> registry.counter(
                "yicore.execution.jobs", "outcome", tag).increment(count));
    }

    public void recordCallbackDeliveryJob(
            String source,
            String outcome,
            long count) {
        if (count <= 0) {
            return;
        }
        String sourceTag = callbackDeliverySource(source);
        String outcomeTag = callbackDeliveryJobOutcome(outcome);
        safely(() -> registry.counter(
                "yicore.callback.delivery.jobs",
                "source", sourceTag,
                "outcome", outcomeTag).increment(count));
    }

    public void recordCallbackAttempt(String outcome, long durationNanos) {
        String tag = callbackAttemptOutcome(outcome);
        safely(() -> {
            registry.counter("yicore.callback.attempts", "outcome", tag).increment();
            record("yicore.callback.attempt.duration", durationNanos, "outcome", tag);
        });
    }

    public void recordOutboundHttp(
            String purpose,
            String outcome,
            Integer status,
            long durationNanos) {
        String purposeTag = outboundHttpPurpose(purpose);
        String outcomeTag = outboundHttpOutcome(outcome);
        String statusTag = httpStatusClass(status);
        safely(() -> {
            registry.counter(
                    "yicore.outbound.http.requests",
                    "purpose", purposeTag,
                    "outcome", outcomeTag,
                    "status_class", statusTag).increment();
            record(
                    "yicore.outbound.http.duration",
                    durationNanos,
                    "purpose", purposeTag,
                    "outcome", outcomeTag,
                    "status_class", statusTag);
        });
    }

    public void recordCallbackDelivery(String outcome, long durationNanos) {
        String tag = callbackDeliveryOutcome(outcome);
        safely(() -> {
            registry.counter("yicore.callback.deliveries", "outcome", tag).increment();
            record("yicore.callback.delivery.duration", durationNanos, "outcome", tag);
        });
    }

    public void recordExecutionRejected() {
        safely(() -> registry.counter("yicore.execution.rejections").increment());
    }

    public void recordRegistryReconciliation(String trigger, String outcome, long durationNanos) {
        String triggerTag = switch (trigger) {
            case "publisher", "listener" -> trigger;
            default -> "unknown";
        };
        String outcomeTag = successOrFailed(outcome);
        safely(() -> {
            registry.counter("yicore.registry.reconciliations",
                    "trigger", triggerTag, "outcome", outcomeTag).increment();
            record("yicore.registry.reconciliation.duration", durationNanos,
                    "trigger", triggerTag, "outcome", outcomeTag);
        });
    }

    public void recordPublication(String operation, String outcome, long durationNanos) {
        String operationTag = switch (operation) {
            case "publish", "rollback" -> operation;
            default -> "unknown";
        };
        String outcomeTag = successOrFailed(outcome);
        safely(() -> {
            registry.counter("yicore.chain.publications",
                    "operation", operationTag, "outcome", outcomeTag).increment();
            record("yicore.chain.publication.duration", durationNanos,
                    "operation", operationTag, "outcome", outcomeTag);
        });
    }

    private void record(String name, long durationNanos, String... tags) {
        Timer.builder(name)
                .tags(tags)
                .publishPercentileHistogram()
                .register(registry)
                .record(Math.max(0L, durationNanos), TimeUnit.NANOSECONDS);
    }

    private static String callbackAttemptOutcome(String outcome) {
        return switch (outcome) {
            case "success", "non_2xx", "error" -> outcome;
            default -> "unknown";
        };
    }

    private static String outboundHttpPurpose(String purpose) {
        return switch (purpose) {
            case "http_data_source", "encrypted_callback" -> purpose;
            default -> "unknown";
        };
    }

    private static String outboundHttpOutcome(String outcome) {
        return switch (outcome) {
            case "response", "target_rejected", "dns_failure", "timeout",
                    "response_too_large", "io_failure", "error" -> outcome;
            default -> "unknown";
        };
    }

    private static String httpStatusClass(Integer status) {
        if (status == null || status < 200 || status >= 600) {
            return "none";
        }
        return status / 100 + "xx";
    }

    private static String callbackDeliveryOutcome(String outcome) {
        return switch (outcome) {
            case "success", "failed" -> outcome;
            default -> "unknown";
        };
    }

    private static String callbackDeliverySource(String source) {
        return switch (source) {
            case "sync", "async" -> source;
            default -> "unknown";
        };
    }

    private static String callbackDeliveryJobOutcome(String outcome) {
        return switch (outcome) {
            case "accepted", "claimed", "recovered", "retried",
                    "delivered", "dead_lettered", "redriven",
                    "claim_failed", "rejected" -> outcome;
            default -> "unknown";
        };
    }

    private static String executionJobOutcome(String outcome) {
        return switch (outcome) {
            case "accepted", "claimed", "recovered", "checkpoint_recovered", "retried",
                    "dead_lettered", "cancelled", "succeeded", "failed",
                    "indeterminate", "claim_failed", "rejected" -> outcome;
            default -> "unknown";
        };
    }

    private double readCount(String metric, LongSupplier source) {
        try {
            return Math.max(0L, source.getAsLong());
        } catch (RuntimeException failure) {
            // Sampling happens after registration, outside safely(). Unknown is not zero.
            recordTelemetryFailure(metric, failure);
            return Double.NaN;
        }
    }

    private static double readTimestamp(Supplier<Instant> source) {
        try {
            Instant value = source.get();
            return value == null ? Double.NaN : value.getEpochSecond();
        } catch (RuntimeException ignored) {
            return Double.NaN;
        }
    }

    private static String dataRetentionDataset(String value) {
        return switch (value) {
            case "exec_step", "execution_job", "callback_delivery", "exec_log", "audit_log" -> value;
            default -> "unknown";
        };
    }

    private static String dataRetentionOperation(String value) {
        return switch (value) {
            case "archive", "cleanup" -> value;
            default -> "unknown";
        };
    }

    private static String dataRetentionTier(String value) {
        return switch (value) {
            case "hot", "archive" -> value;
            default -> "unknown";
        };
    }

    private static String successOrFailed(String outcome) {
        return "success".equals(outcome) ? "success" : "failed";
    }

    private void safely(Runnable measurement) {
        try {
            measurement.run();
        } catch (RuntimeException failure) {
            recordTelemetryFailure("measurement", failure);
        }
    }

    private void recordTelemetryFailure(String operation, RuntimeException failure) {
        if (telemetryFailures != null) {
            try {
                telemetryFailures.increment();
            } catch (RuntimeException ignored) {
                // A broken registry must not affect the business result.
            }
        }
        long now = System.nanoTime();
        long previous = lastTelemetryWarningNanos.get();
        if (previous == 0L || now - previous >= TELEMETRY_WARNING_INTERVAL_NANOS) {
            if (lastTelemetryWarningNanos.compareAndSet(previous, now)) {
                // Query exceptions can contain SQL and parameters; keep only safe metadata.
                log.warn("telemetry measurement failed, operation={} failureType={}",
                        operation, failure.getClass().getSimpleName());
            }
        }
    }
}
