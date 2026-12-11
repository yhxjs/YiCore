/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host.config;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ContainerLaunchConfigTest {
    @Test
    void exposesAllRequiredSecurityAndResourceLimits() {
        ContainerLaunchConfig config = valid();

        assertEquals("worker:latest", config.image());
        assertTrue(config.networkNone());
        assertTrue(config.readOnlyRootFilesystem());
        assertTrue(config.dropAllCapabilities());
        assertTrue(config.noNewPrivileges());
        assertEquals(134_217_728, config.memoryBytes());
        assertEquals(1.0, config.cpuLimit());
        assertEquals(64, config.pidsLimit());
        assertEquals(67_108_864, config.tmpfsBytes());
    }

    @Test
    void rejectsBlankImageOrDisabledSecurityControl() {
        List<Supplier<ContainerLaunchConfig>> invalid = List.of(
                () -> config(" ", true, true, true, true, 1, 1, 1, 1),
                () -> config("image", false, true, true, true, 1, 1, 1, 1),
                () -> config("image", true, false, true, true, 1, 1, 1, 1),
                () -> config("image", true, true, false, true, 1, 1, 1, 1),
                () -> config("image", true, true, true, false, 1, 1, 1, 1)
        );

        invalid.forEach(factory -> assertThrows(IllegalArgumentException.class, factory::get));
    }

    @Test
    void rejectsNonPositiveResourceLimits() {
        List<Supplier<ContainerLaunchConfig>> invalid = List.of(
                () -> config("image", true, true, true, true, 0, 1, 1, 1),
                () -> config("image", true, true, true, true, -1, 1, 1, 1),
                () -> config("image", true, true, true, true, 1, 0, 1, 1),
                () -> config("image", true, true, true, true, 1, -1, 1, 1),
                () -> config("image", true, true, true, true, 1, Double.NaN, 1, 1),
                () -> config("image", true, true, true, true, 1, Double.POSITIVE_INFINITY, 1, 1),
                () -> config("image", true, true, true, true, 1, Double.NEGATIVE_INFINITY, 1, 1),
                () -> config("image", true, true, true, true, 1, 1, 0, 1),
                () -> config("image", true, true, true, true, 1, 1, -1, 1),
                () -> config("image", true, true, true, true, 1, 1, 1, 0),
                () -> config("image", true, true, true, true, 1, 1, 1, -1)
        );

        invalid.forEach(factory -> assertThrows(IllegalArgumentException.class, factory::get));
    }

    private static ContainerLaunchConfig valid() {
        return config("worker:latest", true, true, true, true,
                134_217_728, 1.0, 64, 67_108_864);
    }

    private static ContainerLaunchConfig config(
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
        return new ContainerLaunchConfig(image, networkNone, readOnlyRootFilesystem,
                dropAllCapabilities, noNewPrivileges, memoryBytes, cpuLimit,
                pidsLimit, tmpfsBytes);
    }
}
