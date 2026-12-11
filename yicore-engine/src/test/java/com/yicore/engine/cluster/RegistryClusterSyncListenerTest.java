/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.cluster;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class RegistryClusterSyncListenerTest {

    @Mock
    private RegistryClusterSyncListener.Reconciler reconciler;
    @Mock
    private RegistrySyncRedisBridge redisBridge;

    private RegistryClusterSyncProperties properties;
    private RegistryInstanceId instanceId;
    private RegistryClusterSyncListener listener;

    @BeforeEach
    void setUp() {
        properties = new RegistryClusterSyncProperties();
        properties.setEnabled(true);
        instanceId = new RegistryInstanceId();
        listener = new RegistryClusterSyncListener(properties, instanceId, reconciler, redisBridge);
    }

    @Test
    void lowerAndDuplicateRevisionsAreIgnored() {
        listener.onEvent(event(RegistryResourceType.CHAIN, RegistrySyncAction.PUBLISH,
                "orders", 9L, "other"));
        listener.onEvent(event(RegistryResourceType.CHAIN, RegistrySyncAction.UNLOAD,
                "orders", 8L, "other"));
        listener.onEvent(event(RegistryResourceType.CHAIN, RegistrySyncAction.UNLOAD,
                "orders", 9L, "other"));

        verify(reconciler).reconcileAuthoritativeState();
        org.mockito.Mockito.verifyNoMoreInteractions(reconciler);
        org.junit.jupiter.api.Assertions.assertEquals(9L,
                listener.appliedRevision(RegistryResourceType.CHAIN, "orders"));
    }

    @Test
    void reconcileFailureRestoresThePreviouslyAppliedRevision() {
        listener.onEvent(event(RegistryResourceType.CHAIN, RegistrySyncAction.PUBLISH,
                "orders", 4L, "other"));
        doThrow(new IllegalStateException("reconcile failed"))
                .when(reconciler).reconcileAuthoritativeState();

        listener.onEvent(event(RegistryResourceType.CHAIN, RegistrySyncAction.UNLOAD,
                "orders", 9L, "other"));

        assertEquals(4L, listener.appliedRevision(RegistryResourceType.CHAIN, "orders"));
        verify(reconciler, times(2)).reconcileAuthoritativeState();
    }

    @Test
    void failedRevisionCanBeRetriedAndAppliedByALaterEvent() {
        doThrow(new IllegalStateException("reconcile failed"))
                .doNothing()
                .when(reconciler).reconcileAuthoritativeState();
        RegistrySyncEvent event = event(RegistryResourceType.CHAIN, RegistrySyncAction.PUBLISH,
                "orders", 9L, "other");

        listener.onEvent(event);
        assertEquals(0L, listener.appliedRevision(RegistryResourceType.CHAIN, "orders"));

        listener.onEvent(event);

        assertEquals(9L, listener.appliedRevision(RegistryResourceType.CHAIN, "orders"));
        verify(reconciler, times(2)).reconcileAuthoritativeState();
    }

    @Test
    void failedOlderReconcileCannotRollBackAConcurrentNewerRevision() throws Exception {
        CountDownLatch olderStarted = new CountDownLatch(1);
        CountDownLatch releaseOlder = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        RegistryClusterSyncListener concurrentListener = new RegistryClusterSyncListener(
                properties, instanceId, () -> {
                    if (calls.incrementAndGet() != 1) {
                        return;
                    }
                    olderStarted.countDown();
                    try {
                        releaseOlder.await();
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException("interrupted", interrupted);
                    }
                    throw new IllegalStateException("older reconcile failed");
                }, redisBridge);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            var older = executor.submit(() -> concurrentListener.onEvent(event(
                    RegistryResourceType.CHAIN, RegistrySyncAction.PUBLISH,
                    "orders", 9L, "other")));
            assertTrue(olderStarted.await(2, TimeUnit.SECONDS));

            concurrentListener.onEvent(event(RegistryResourceType.CHAIN,
                    RegistrySyncAction.PUBLISH, "orders", 10L, "other"));
            releaseOlder.countDown();
            older.get(2, TimeUnit.SECONDS);

            assertEquals(10L, concurrentListener.appliedRevision(
                    RegistryResourceType.CHAIN, "orders"));
        } finally {
            releaseOlder.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void wakeUpMetadataDoesNotOverrideGovernanceRevisionOrdering() {
        listener.onEvent(event(RegistryResourceType.CHAIN, RegistrySyncAction.PUBLISH,
                "orders", "1", "a".repeat(64), 5L, "other", Instant.parse("2025-01-01T00:00:00Z")));
        listener.onEvent(event(RegistryResourceType.CHAIN, RegistrySyncAction.UNLOAD,
                "orders", "99", "b".repeat(64), 5L, "other", Instant.parse("2030-01-01T00:00:00Z")));
        listener.onEvent(event(RegistryResourceType.CHAIN, RegistrySyncAction.UNLOAD,
                "orders", null, null, 6L, "other", Instant.EPOCH));

        verify(reconciler, times(2)).reconcileAuthoritativeState();
        assertEquals(6L, listener.appliedRevision(RegistryResourceType.CHAIN, "orders"));
    }

    @Test
    void sameCodeDifferentResourceTypesKeepIndependentRevisions() {
        listener.onEvent(event(RegistryResourceType.CHAIN, RegistrySyncAction.PUBLISH,
                "shared", 11L, "other"));
        listener.onEvent(event(RegistryResourceType.SCRIPT, RegistrySyncAction.PUBLISH,
                "shared", 3L, "other"));

        org.junit.jupiter.api.Assertions.assertEquals(11L,
                listener.appliedRevision(RegistryResourceType.CHAIN, "shared"));
        org.junit.jupiter.api.Assertions.assertEquals(3L,
                listener.appliedRevision(RegistryResourceType.SCRIPT, "shared"));
        org.mockito.Mockito.verify(reconciler, org.mockito.Mockito.times(2))
                .reconcileAuthoritativeState();
    }

    @Test
    void seycAndInvalidEventsAreIgnored() {
        listener.onEvent(event(RegistryResourceType.CHAIN, RegistrySyncAction.PUBLISH,
                "orders", 1L, instanceId.get()));
        listener.onEvent(null);
        verifyNoInteractions(reconciler);
    }

    @Test
    void subscribeRegistersOnlyTheRevisionedRegistryChannel() {
        listener.subscribe();

        verify(redisBridge).subscribe(
                org.mockito.ArgumentMatchers.eq(RegistryClusterSyncPublisher.CHANNEL),
                org.mockito.ArgumentMatchers.any());
    }

    private static RegistrySyncEvent event(RegistryResourceType type, RegistrySyncAction action,
                                           String code, long revision, String source) {
        return event(type, action, code, "5", "d".repeat(64), revision, source, Instant.now());
    }

    private static RegistrySyncEvent event(RegistryResourceType type, RegistrySyncAction action,
                                           String code, String version, String hash, long revision,
                                           String source, Instant timestamp) {
        return new RegistrySyncEvent(type, action, code, version, hash, revision, source, timestamp);
    }
}
