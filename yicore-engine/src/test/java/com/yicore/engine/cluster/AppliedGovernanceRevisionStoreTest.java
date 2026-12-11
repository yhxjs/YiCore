/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.cluster;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AppliedGovernanceRevisionStoreTest {

    @Test
    void revisionsAreTrackedByResourceTypeAndCode() {
        AppliedGovernanceRevisionStore store = new AppliedGovernanceRevisionStore();

        assertTrue(store.markIfNewer(RegistryResourceType.CHAIN, "shared", 8L));
        assertFalse(store.markIfNewer(RegistryResourceType.CHAIN, "shared", 8L));
        assertFalse(store.markIfNewer(RegistryResourceType.CHAIN, "shared", 7L));
        assertTrue(store.markIfNewer(RegistryResourceType.SCRIPT, "shared", 3L));

        assertEquals(8L, store.appliedRevision(RegistryResourceType.CHAIN, "shared"));
        assertEquals(3L, store.appliedRevision(RegistryResourceType.SCRIPT, "shared"));
    }
}
