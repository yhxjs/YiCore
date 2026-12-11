/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.cluster;

/** Publishes resource changes after the authoring transaction commits. */
public interface RegistryClusterSyncPublisherPort {

    void publishAfterCommit(RegistrySyncEvent event);

    default void publishAfterCommit(RegistryResourceType resourceType,
                                    RegistrySyncAction action,
                                    String resourceCode,
                                    String version,
                                    String hash,
                                    long governanceRevision) {
        publishAfterCommit(new RegistrySyncEvent(resourceType, action, resourceCode,
                version, hash, governanceRevision, null, java.time.Instant.now()));
    }
}
