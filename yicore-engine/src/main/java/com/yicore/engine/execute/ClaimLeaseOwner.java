/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute;

import java.util.UUID;

/** A fresh claim identity that fits the existing lease_owner varchar(192). */
public final class ClaimLeaseOwner {
    private static final int INSTANCE_PREFIX_MAX_LENGTH = 159;

    private ClaimLeaseOwner() {
    }

    public static String create(String instanceId) {
        String prefix = instanceId.substring(0, Math.min(instanceId.length(), INSTANCE_PREFIX_MAX_LENGTH));
        return prefix + ":" + UUID.randomUUID().toString().replace("-", "");
    }
}
