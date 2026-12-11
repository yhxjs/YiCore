/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute.job;

import com.yicore.engine.execute.ExecutionProperties;
import com.yicore.engine.observability.OperationalMetrics;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.Map;
import java.util.function.BiConsumer;

/**
 * 异步执行任务的租约管理器：为在跑任务续约，并恢复过期租约。
 *
 * <p>从 {@link AsyncExecutionWorker} 拆出的租约族逻辑。在跑任务集合与
 * 租约丢失后的取消动作仍归属 worker，续约时由调用方传入。</p>
 */
public class ExecutionLeaseManager {

    private final AsyncExecutionLeaseService leases;
    private final ExecutionProperties properties;
    private final Clock clock;
    private OperationalMetrics operationalMetrics;

    public ExecutionLeaseManager(
            AsyncExecutionLeaseService leases,
            ExecutionProperties properties,
            Clock clock) {
        this.leases = Objects.requireNonNull(leases, "leases");
        this.properties = Objects.requireNonNull(properties, "properties");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public void setOperationalMetrics(OperationalMetrics operationalMetrics) {
        this.operationalMetrics = operationalMetrics;
    }

    public int renewLeases(Map<Long, String> activeJobs, BiConsumer<Long, String> onLeaseLost) {
        Instant now = clock.instant();
        Instant leaseUntil = now.plusMillis(leaseDurationMs());
        int renewed = 0;
        for (Map.Entry<Long, String> active : activeJobs.entrySet()) {
            Long execId = active.getKey();
            String claimOwner = active.getValue();
            if (leases.renewOwnedLease(execId, claimOwner, leaseUntil, now)) {
                renewed++;
            } else {
                onLeaseLost.accept(execId, claimOwner);
            }
        }
        return renewed;
    }

    public int recoverExpiredLeases() {
        AsyncExecutionLeaseService.RecoverySummary recovered = leases.recoverExpired(clock.instant());
        recordJobs("recovered", recovered.requeued() + recovered.checkpointed());
        recordJobs("checkpoint_recovered", recovered.checkpointed());
        recordJobs("indeterminate", recovered.indeterminate());
        recordJobs("failed", recovered.failed());
        recordJobs("dead_lettered", recovered.failed());
        return recovered.total();
    }

    public void recoverOnStartup() {
        recoverExpiredLeases();
    }

    long leaseDurationMs() {
        return Math.max(1L, properties.getAsync().getLeaseDurationMs());
    }

    private void recordJobs(String outcome, long count) {
        if (operationalMetrics != null) {
            operationalMetrics.recordExecutionJobs(outcome, count);
        }
    }
}
