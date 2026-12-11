/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute.job;

import com.yicore.engine.execute.ExecutionProperties;
import com.yicore.engine.observability.OperationalMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ExecutionLeaseManagerTest {

    private static final Instant NOW = Instant.parse("2026-08-05T02:00:00Z");
    private static final String OWNER = "worker-a";

    @Mock
    private AsyncExecutionLeaseService leases;

    private ExecutionProperties properties;
    private SimpleMeterRegistry meterRegistry;
    private ExecutionLeaseManager manager;

    @BeforeEach
    void setUp() {
        properties = new ExecutionProperties();
        meterRegistry = new SimpleMeterRegistry();
        manager = new ExecutionLeaseManager(
                leases, properties, Clock.fixed(NOW, ZoneOffset.UTC));
        manager.setOperationalMetrics(new OperationalMetrics(meterRegistry));
    }

    @Test
    void renewLeasesExtendsEveryActiveJobWithConfiguredLease() {
        when(leases.renewOwnedLease(41L, OWNER + ":41", NOW.plusSeconds(60), NOW))
                .thenReturn(true);
        when(leases.renewOwnedLease(42L, OWNER + ":42", NOW.plusSeconds(60), NOW))
                .thenReturn(true);
        List<Long> lost = new ArrayList<>();

        assertEquals(2, manager.renewLeases(Map.of(41L, OWNER + ":41", 42L, OWNER + ":42"),
                (id, owner) -> lost.add(id)));

        verify(leases).renewOwnedLease(41L, OWNER + ":41", NOW.plusSeconds(60), NOW);
        verify(leases).renewOwnedLease(42L, OWNER + ":42", NOW.plusSeconds(60), NOW);
        assertTrue(lost.isEmpty());
    }

    @Test
    void renewLeasesReportsLostLeasesWithoutStoppingTheRemainingOnes() {
        when(leases.renewOwnedLease(41L, OWNER + ":41", NOW.plusSeconds(60), NOW))
                .thenReturn(false);
        when(leases.renewOwnedLease(42L, OWNER + ":42", NOW.plusSeconds(60), NOW))
                .thenReturn(true);
        List<Long> lost = new ArrayList<>();

        assertEquals(1, manager.renewLeases(Map.of(41L, OWNER + ":41", 42L, OWNER + ":42"),
                (id, owner) -> lost.add(id)));

        assertEquals(List.of(41L), lost);
    }

    @Test
    void leaseLostCallbackReceivesTheIdentityThatFailedRenewalEvenAfterReclaim() {
        Map<Long, String> active = new ConcurrentHashMap<>();
        active.put(42L, OWNER + ":old");
        when(leases.renewOwnedLease(42L, OWNER + ":old", NOW.plusSeconds(60), NOW))
                .thenAnswer(ignored -> {
                    active.put(42L, OWNER + ":new");
                    return false;
                });
        List<String> lost = new ArrayList<>();

        assertEquals(0, manager.renewLeases(active, (id, owner) -> lost.add(id + ":" + owner)));

        assertEquals(List.of("42:" + OWNER + ":old"), lost);
        assertEquals(OWNER + ":new", active.get(42L));
    }

    @Test
    void recoverExpiredLeasesRequeuesExpiredLeases() {
        when(leases.recoverExpired(NOW))
                .thenReturn(new AsyncExecutionLeaseService.RecoverySummary(2, 0, 0, 0));

        assertEquals(2, manager.recoverExpiredLeases());
        verify(leases).recoverExpired(NOW);
        assertEquals(2, jobMetric("recovered"));
    }

    @Test
    void recoverExpiredLeasesReportsZeroWhenNothingHasExpired() {
        when(leases.recoverExpired(NOW))
                .thenReturn(new AsyncExecutionLeaseService.RecoverySummary(0, 0, 0, 0));

        assertEquals(0, manager.recoverExpiredLeases());
    }

    @Test
    void recoverOnStartupRunsTheExpiredLeaseRecovery() {
        when(leases.recoverExpired(NOW))
                .thenReturn(new AsyncExecutionLeaseService.RecoverySummary(3, 0, 0, 0));

        manager.recoverOnStartup();

        verify(leases).recoverExpired(NOW);
        assertEquals(3, jobMetric("recovered"));
    }

    @Test
    void recoveryReportsCheckpointUnknownAndDeadLetterOutcomesSeparately() {
        when(leases.recoverExpired(NOW))
                .thenReturn(new AsyncExecutionLeaseService.RecoverySummary(2, 3, 4, 5));

        assertEquals(14, manager.recoverExpiredLeases());
        assertEquals(5, jobMetric("recovered"));
        assertEquals(3, jobMetric("checkpoint_recovered"));
        assertEquals(4, jobMetric("indeterminate"));
        assertEquals(5, jobMetric("failed"));
        assertEquals(5, jobMetric("dead_lettered"));
    }

    private double jobMetric(String outcome) {
        return meterRegistry.get("yicore.execution.jobs")
                .tag("outcome", outcome).counter().count();
    }
}
