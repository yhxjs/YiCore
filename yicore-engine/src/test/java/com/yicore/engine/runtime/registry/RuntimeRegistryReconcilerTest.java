/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.registry;

import com.yicore.engine.domain.po.YcChain;
import com.yicore.engine.mapper.YcChainMapper;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RuntimeRegistryReconcilerTest {

    @Test
    void publicationAfterLoadingAnOlderSnapshotIsPickedUpByTheNextScheduledReconcile() {
        RuntimeRegistrySnapshot older = snapshot(1, identity("orders", "1", 3));
        RuntimeRegistrySnapshot latest = snapshot(2, identity("orders", "2", 4));
        AtomicReference<RuntimeRegistrySnapshot> installed = new AtomicReference<>(older);
        RuntimeRegistryStartupLoader loader = mock(RuntimeRegistryStartupLoader.class);
        when(loader.loadAuthoritativeState()).thenAnswer(invocation -> older)
                .thenAnswer(invocation -> {
                    installed.set(latest);
                    return latest;
                });
        when(loader.snapshot()).thenAnswer(invocation -> installed.get());
        PublishedRootEligibility eligibility = mock(PublishedRootEligibility.class);
        when(eligibility.findEligibleRootFingerprints()).thenReturn(List.of(root("orders", 2, 4L)));
        RuntimeRegistryReconciler reconciler = new RuntimeRegistryReconciler(loader, eligibility);

        reconciler.reconcileAuthoritativeState();

        assertSame(latest, reconciler.reconcileScheduledWithGuard());
        verify(loader, times(2)).loadAuthoritativeState();
    }

    @Test
    void concurrentPublicationDuringRebuildDoesNotMarkTheNewVersionAsInstalled() throws Exception {
        RuntimeRegistrySnapshot older = snapshot(1, identity("orders", "1", 3));
        RuntimeRegistrySnapshot latest = snapshot(2, identity("orders", "2", 4));
        AtomicReference<RuntimeRegistrySnapshot> installed = new AtomicReference<>(older);
        AtomicReference<List<YcChain>> databaseRoots = new AtomicReference<>(
                List.of(root("orders", 1, 3L)));
        CountDownLatch oldRootsLoaded = new CountDownLatch(1);
        CountDownLatch publicationFinished = new CountDownLatch(1);
        AtomicInteger loads = new AtomicInteger();
        RuntimeRegistryStartupLoader loader = mock(RuntimeRegistryStartupLoader.class);
        when(loader.snapshot()).thenAnswer(invocation -> installed.get());
        when(loader.loadAuthoritativeState()).thenAnswer(invocation -> {
            if (loads.incrementAndGet() == 1) {
                oldRootsLoaded.countDown();
                assertTrue(publicationFinished.await(5, TimeUnit.SECONDS));
                installed.set(older);
                return older;
            }
            installed.set(latest);
            return latest;
        });
        PublishedRootEligibility eligibility = mock(PublishedRootEligibility.class);
        when(eligibility.findEligibleRootFingerprints()).thenAnswer(invocation -> databaseRoots.get());
        RuntimeRegistryReconciler reconciler = new RuntimeRegistryReconciler(loader, eligibility);

        try (var executor = Executors.newSingleThreadExecutor()) {
            var rebuild = executor.submit(reconciler::reconcileAuthoritativeState);
            try {
                assertTrue(oldRootsLoaded.await(5, TimeUnit.SECONDS));
                databaseRoots.set(List.of(root("orders", 2, 4L)));
            } finally {
                publicationFinished.countDown();
            }
            rebuild.get(5, TimeUnit.SECONDS);
        }

        assertSame(latest, reconciler.reconcileScheduledWithGuard());
        assertEquals(2, loads.get());
    }

    @Test
    void unchangedInstalledStartupSnapshotSkipsRebuildRegardlessOfDatabaseRowOrder() {
        RuntimeRegistrySnapshot installed = snapshot(1,
                identity("orders", "1", 3), identity("risk", "2", 0));
        RuntimeRegistryStartupLoader loader = mock(RuntimeRegistryStartupLoader.class);
        when(loader.snapshot()).thenReturn(installed);
        when(loader.loadAuthoritativeState()).thenReturn(installed);
        PublishedRootEligibility eligibility = mock(PublishedRootEligibility.class);
        YcChain orders = root("orders", 1, 3L);
        YcChain risk = root("risk", 2, 0L);
        when(eligibility.findEligibleRootFingerprints()).thenReturn(
                List.of(orders, risk), List.of(risk, orders));
        RuntimeRegistryReconciler reconciler = new RuntimeRegistryReconciler(loader, eligibility);

        assertSame(installed, reconciler.reconcileScheduledWithGuard());
        assertSame(installed, reconciler.reconcileScheduledWithGuard());

        verify(loader, never()).loadAuthoritativeState();
    }

    @Test
    void emptyRootsStillInitializeAnUninstalledGenerationAfterStartupFailure() {
        RuntimeRegistryStartupLoader loader = mock(RuntimeRegistryStartupLoader.class);
        RuntimeRegistrySnapshot initialized = snapshot(1);
        when(loader.snapshot()).thenReturn(RuntimeRegistrySnapshot.empty());
        when(loader.loadAuthoritativeState()).thenReturn(initialized);
        PublishedRootEligibility eligibility = mock(PublishedRootEligibility.class);
        when(eligibility.findEligibleRootFingerprints()).thenReturn(List.of());

        assertSame(initialized, new RuntimeRegistryReconciler(loader, eligibility)
                .reconcileScheduledWithGuard());

        verify(loader).loadAuthoritativeState();
    }

    @Test
    void emptyRootsSkipRebuildOnceAnEmptyGenerationWasInstalled() {
        RuntimeRegistryStartupLoader loader = mock(RuntimeRegistryStartupLoader.class);
        RuntimeRegistrySnapshot installed = snapshot(1);
        when(loader.snapshot()).thenReturn(installed);
        PublishedRootEligibility eligibility = mock(PublishedRootEligibility.class);
        when(eligibility.findEligibleRootFingerprints()).thenReturn(List.of());

        assertSame(installed, new RuntimeRegistryReconciler(loader, eligibility)
                .reconcileScheduledWithGuard());

        verify(loader, never()).loadAuthoritativeState();
    }

    @Test
    void eligibilityVersionAndGovernanceChangesRebuildTheInstalledSnapshot() {
        YcChain orders = root("orders", 1, 3L);
        YcChainMapper mapper = mock(YcChainMapper.class);
        when(mapper.selectList(any())).thenReturn(List.of(orders));
        PublishedRootEligibility eligibility = new PublishedRootEligibility(mapper);
        AtomicReference<RuntimeRegistrySnapshot> installed = new AtomicReference<>(
                snapshot(1, identity("orders", "1", 3)));
        RuntimeRegistryStartupLoader loader = mock(RuntimeRegistryStartupLoader.class);
        when(loader.snapshot()).thenAnswer(invocation -> installed.get());
        when(loader.loadAuthoritativeState()).thenAnswer(invocation -> {
            RegistryIdentity[] identities = eligibility.findEligibleRoots().stream()
                    .map(row -> identity(row.getChainName(),
                            row.getPublishedVersionNo().toString(), row.getRegistryRevision()))
                    .toArray(RegistryIdentity[]::new);
            RuntimeRegistrySnapshot next = snapshot(installed.get().generation() + 1, identities);
            installed.set(next);
            return next;
        });
        RuntimeRegistryReconciler reconciler = new RuntimeRegistryReconciler(loader, eligibility);

        orders.setEnable(0);
        assertEquals(Map.of(), reconciler.reconcileScheduledWithGuard().identities());
        orders.setEnable(1);
        assertEquals("1", reconciler.reconcileScheduledWithGuard().identities()
                .get("orders").version());
        orders.setPublishedVersionNo(2);
        assertEquals("2", reconciler.reconcileScheduledWithGuard().identities()
                .get("orders").version());
        orders.setRegistryRevision(4L);
        assertEquals(4L, reconciler.reconcileScheduledWithGuard().identities()
                .get("orders").governanceRevision());
        orders.setDelFlag("2");
        assertEquals(Map.of(), reconciler.reconcileScheduledWithGuard().identities());
        orders.setDelFlag("0");
        reconciler.reconcileScheduledWithGuard();
        orders.setPublishedVersionNo(null);
        assertEquals(Map.of(), reconciler.reconcileScheduledWithGuard().identities());

        verify(loader, times(7)).loadAuthoritativeState();
    }

    @Test
    void rootNamesContainingFingerprintDelimitersCannotHideAChangedRootSet() {
        RuntimeRegistrySnapshot older = snapshot(1,
                identity("a", "1", 2), identity("b", "1", 2));
        RuntimeRegistrySnapshot latest = snapshot(2, identity("a:1:2|b", "1", 2));
        AtomicReference<RuntimeRegistrySnapshot> installed = new AtomicReference<>(older);
        RuntimeRegistryStartupLoader loader = mock(RuntimeRegistryStartupLoader.class);
        when(loader.snapshot()).thenAnswer(invocation -> installed.get());
        when(loader.loadAuthoritativeState()).thenReturn(older).thenAnswer(invocation -> {
            installed.set(latest);
            return latest;
        });
        PublishedRootEligibility eligibility = mock(PublishedRootEligibility.class);
        when(eligibility.findEligibleRootFingerprints()).thenReturn(
                List.of(root("a", 1, 2L), root("b", 1, 2L)));
        RuntimeRegistryReconciler reconciler = new RuntimeRegistryReconciler(loader, eligibility);

        reconciler.reconcileAuthoritativeState();
        when(eligibility.findEligibleRootFingerprints()).thenReturn(List.of(root("a:1:2|b", 1, 2L)));

        assertSame(latest, reconciler.reconcileScheduledWithGuard());
    }

    @Test
    void periodicReconcileDelegatesToTheAuthoritativeStartupLoader() {
        RuntimeRegistryStartupLoader loader = mock(RuntimeRegistryStartupLoader.class);
        RuntimeRegistryReconciler reconciler = new RuntimeRegistryReconciler(loader, mock(PublishedRootEligibility.class));

        reconciler.reconcileAuthoritativeState();

        verify(loader).loadAuthoritativeState();
    }

    @Test
    void authoritativeReconcilePropagatesFailureToPublisherAndListener() {
        RuntimeRegistryStartupLoader loader = mock(RuntimeRegistryStartupLoader.class);
        doThrow(new IllegalStateException("replace failed"))
                .when(loader).loadAuthoritativeState();
        RuntimeRegistryReconciler reconciler = new RuntimeRegistryReconciler(loader, mock(PublishedRootEligibility.class));

        assertThrows(IllegalStateException.class, reconciler::reconcileAuthoritativeState);
    }

    @Test
    void periodicWrapperRemainsScheduled() throws Exception {
        assertNotNull(RuntimeRegistryReconciler.class
                .getMethod("reconcileScheduled")
                .getAnnotation(Scheduled.class));
    }

    private static YcChain root(String code, int version, Long revision) {
        YcChain root = new YcChain();
        root.setChainName(code);
        root.setPublishedVersionNo(version);
        root.setRegistryRevision(revision);
        root.setEnable(1);
        root.setDelFlag("0");
        return root;
    }

    private static RegistryIdentity identity(String code, String version, long revision) {
        return new RegistryIdentity(code, version, "hash-" + code + "-" + version, revision);
    }

    private static RuntimeRegistrySnapshot snapshot(long generation, RegistryIdentity... identities) {
        Map<String, RegistryIdentity> roots = new java.util.LinkedHashMap<>();
        for (RegistryIdentity identity : identities) {
            roots.put(identity.resourceCode(), identity);
        }
        return new RuntimeRegistrySnapshot(generation, Map.of(), Map.of(), roots);
    }
}
