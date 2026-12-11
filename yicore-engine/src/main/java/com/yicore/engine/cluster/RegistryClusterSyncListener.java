/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.cluster;

import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Objects;

/**
 * Consumes registry events as wake-up signals. The event payload is never used
 * as authoritative state; a newer composite revision simply triggers a full
 * database-backed reconcile.
 */
public final class RegistryClusterSyncListener {

    private static final Logger log = LoggerFactory.getLogger(RegistryClusterSyncListener.class);

    private final RegistryClusterSyncProperties properties;
    private final RegistryInstanceId instanceId;
    private final Reconciler reconciler;
    private final RegistrySyncRedisBridge redisBridge;
    private final AppliedGovernanceRevisionStore revisions;

    public RegistryClusterSyncListener(RegistryClusterSyncProperties properties,
                                       RegistryInstanceId instanceId,
                                       Reconciler reconciler,
                                       RegistrySyncRedisBridge redisBridge) {
        this.properties = Objects.requireNonNull(properties, "properties");
        this.instanceId = Objects.requireNonNull(instanceId, "instanceId");
        this.reconciler = Objects.requireNonNull(reconciler, "reconciler");
        this.redisBridge = Objects.requireNonNull(redisBridge, "redisBridge");
        this.revisions = new AppliedGovernanceRevisionStore();
    }

    public void subscribe() {
        if (!properties.isEnabled()) {
            return;
        }
        try {
            redisBridge.subscribe(RegistryClusterSyncPublisher.CHANNEL, this::onEvent);
        } catch (Exception failure) {
            log.error("registry sync subscribe failed: {}", failure.getMessage(), failure);
        }
    }

    void onEvent(RegistrySyncEvent event) {
        if (event == null || event.resourceType() == null || event.action() == null
                || StringUtils.isBlank(event.resourceCode())) {
            return;
        }
        if (StringUtils.equals(instanceId.get(), event.sourceInstanceId())) {
            return;
        }
        long previous = revisions.appliedRevision(event.resourceType(), event.resourceCode());
        if (!revisions.markIfNewer(event.resourceType(), event.resourceCode(),
                event.governanceRevision())) {
            return;
        }
        try {
            reconciler.reconcileAuthoritativeState();
        } catch (Exception failure) {
            revisions.restoreIfCurrent(event.resourceType(), event.resourceCode(),
                    event.governanceRevision(), previous);
            log.error("registry sync reconcile failed: resourceType={} code={} revision={}: {}",
                    event.resourceType(), event.resourceCode(), event.governanceRevision(),
                    failure.getMessage(), failure);
        }
    }

    public long appliedRevision(RegistryResourceType resourceType, String resourceCode) {
        return revisions.appliedRevision(resourceType, resourceCode);
    }

    @FunctionalInterface
    public interface Reconciler {
        void reconcileAuthoritativeState();
    }
}
