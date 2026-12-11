/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.cluster;

import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.Objects;

/**
 * Revisioned registry publisher. A transaction registers one after-commit
 * callback; the callback first rebuilds the local authoritative snapshot and
 * only then emits the Redis wake-up event.
 */
public class RegistryClusterSyncPublisher implements RegistryClusterSyncPublisherPort {

    public static final String CHANNEL = "yicore:registry:sync";

    private static final Logger log = LoggerFactory.getLogger(RegistryClusterSyncPublisher.class);

    private final RegistryClusterSyncProperties properties;
    private final RegistryInstanceId instanceId;
    private final RegistrySyncRedisBridge redisBridge;
    private final Reconciler reconciler;

    public RegistryClusterSyncPublisher(RegistryClusterSyncProperties properties,
                                        RegistryInstanceId instanceId,
                                        RegistrySyncRedisBridge redisBridge,
                                        Reconciler reconciler) {
        this.properties = Objects.requireNonNull(properties, "properties");
        this.instanceId = Objects.requireNonNull(instanceId, "instanceId");
        this.redisBridge = Objects.requireNonNull(redisBridge, "redisBridge");
        this.reconciler = Objects.requireNonNull(reconciler, "reconciler");
    }

    @Override
    public void publishAfterCommit(RegistrySyncEvent input) {
        if (input == null) {
            return;
        }
        RegistrySyncEvent event = input.withSourceInstanceId(
                StringUtils.defaultIfBlank(input.sourceInstanceId(), instanceId.get()));
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    publishNow(event);
                }
            });
        } else {
            publishNow(event);
        }
    }

    @Override
    public void publishAfterCommit(RegistryResourceType resourceType,
                                   RegistrySyncAction action,
                                   String resourceCode,
                                   String version,
                                   String hash,
                                   long governanceRevision) {
        publishAfterCommit(new RegistrySyncEvent(resourceType, action, resourceCode, version, hash,
                governanceRevision, instanceId.get(), Instant.now()));
    }

    private void publishNow(RegistrySyncEvent event) {
        // 事务已提交，重建失败交由定时对账恢复，仍发送 Redis 唤醒。
        try {
            reconciler.reconcileAuthoritativeState();
        } catch (RuntimeException failure) {
            log.error("local registry reconcile after publish failed, relying on scheduled reconciliation: "
                            + "resourceType={} code={} revision={}: {}",
                    event.resourceType(), event.resourceCode(), event.governanceRevision(),
                    failure.getMessage(), failure);
        }
        if (!properties.isEnabled()) {
            return;
        }
        try {
            redisBridge.publish(CHANNEL, event);
            log.info("registry sync published: resourceType={} action={} code={} revision={} from={}",
                    event.resourceType(), event.action(), event.resourceCode(),
                    event.governanceRevision(), event.sourceInstanceId());
        } catch (Exception failure) {
            log.error("registry sync publish failed: resourceType={} code={} revision={}: {}",
                    event.resourceType(), event.resourceCode(), event.governanceRevision(),
                    failure.getMessage(), failure);
        }
    }

    @FunctionalInterface
    public interface Reconciler {
        void reconcileAuthoritativeState();
    }
}
