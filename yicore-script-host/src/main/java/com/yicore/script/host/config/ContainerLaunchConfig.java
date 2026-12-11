/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host.config;

public record ContainerLaunchConfig(
        String image,
        boolean networkNone,
        boolean readOnlyRootFilesystem,
        boolean dropAllCapabilities,
        boolean noNewPrivileges,
        long memoryBytes,
        double cpuLimit,
        int pidsLimit,
        long tmpfsBytes
) {
    public ContainerLaunchConfig {
        if (image == null || image.isBlank()) {
            throw new IllegalArgumentException("image must not be blank");
        }
        if (!networkNone || !readOnlyRootFilesystem || !dropAllCapabilities
                || !noNewPrivileges) {
            throw new IllegalArgumentException("all container security controls must be enabled");
        }
        if (memoryBytes <= 0 || !Double.isFinite(cpuLimit) || cpuLimit <= 0
                || pidsLimit <= 0 || tmpfsBytes <= 0) {
            throw new IllegalArgumentException("container resource limits must be positive");
        }
    }
}
