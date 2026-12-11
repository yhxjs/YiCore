/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.cluster;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class RegistryClusterSyncPublisherTest {

    @Mock
    private RegistrySyncRedisBridge redisBridge;
    @Mock
    private RegistryClusterSyncPublisher.Reconciler reconciler;

    private RegistryClusterSyncProperties properties;
    private RegistryInstanceId instanceId;
    private RegistryClusterSyncPublisher publisher;

    @BeforeEach
    void setUp() {
        properties = new RegistryClusterSyncProperties();
        properties.setEnabled(true);
        instanceId = new RegistryInstanceId();
        publisher = new RegistryClusterSyncPublisher(properties, instanceId, redisBridge, reconciler);
    }

    @AfterEach
    void tearDown() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void noTransactionReconcilesBeforePublishingRevisionedEvent() {
        RegistrySyncEvent event = new RegistrySyncEvent(
                RegistryResourceType.CHAIN, RegistrySyncAction.PUBLISH,
                "orders", "5", "a".repeat(64), 19L, null, Instant.now());

        publisher.publishAfterCommit(event);

        InOrder order = inOrder(reconciler, redisBridge);
        order.verify(reconciler).reconcileAuthoritativeState();
        order.verify(redisBridge).publish(eq(RegistryClusterSyncPublisher.CHANNEL), any(RegistrySyncEvent.class));
    }

    @Test
    void transactionDefersReconcileAndPublishUntilCommit() {
        TransactionSynchronizationManager.initSynchronization();
        RegistrySyncEvent event = new RegistrySyncEvent(
                RegistryResourceType.SCRIPT, RegistrySyncAction.PUBLISH,
                "calc", "2", "b".repeat(64), 4L, null, Instant.now());

        publisher.publishAfterCommit(event);
        verifyNoInteractions(reconciler, redisBridge);

        for (TransactionSynchronization synchronization :
                TransactionSynchronizationManager.getSynchronizations()) {
            synchronization.afterCommit();
        }

        verify(reconciler).reconcileAuthoritativeState();
        verify(redisBridge).publish(eq(RegistryClusterSyncPublisher.CHANNEL), any(RegistrySyncEvent.class));
    }

    @Test
    void reconcileFailureIsContainedAndStillBroadcasts() {
        org.mockito.Mockito.doThrow(new IllegalStateException("replace failed"))
                .when(reconciler).reconcileAuthoritativeState();
        RegistrySyncEvent event = new RegistrySyncEvent(
                RegistryResourceType.CHAIN, RegistrySyncAction.UNLOAD,
                "orders", "5", "c".repeat(64), 20L, null, Instant.now());

        assertDoesNotThrow(() -> publisher.publishAfterCommit(event));
        verify(redisBridge).publish(eq(RegistryClusterSyncPublisher.CHANNEL), any(RegistrySyncEvent.class));
    }

    @Test
    void disabledClusterSyncStillReconcilesLocallyWithoutBroadcasting() {
        properties.setEnabled(false);
        RegistrySyncEvent event = new RegistrySyncEvent(
                RegistryResourceType.CHAIN, RegistrySyncAction.UNLOAD,
                "orders", "5", "d".repeat(64), 21L, null, Instant.now());

        publisher.publishAfterCommit(event);

        verify(reconciler).reconcileAuthoritativeState();
        verifyNoInteractions(redisBridge);
    }
}
