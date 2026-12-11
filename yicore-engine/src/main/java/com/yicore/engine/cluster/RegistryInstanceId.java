/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.cluster;

import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.util.UUID;

@Component
public class RegistryInstanceId {
    private final String id;

    public RegistryInstanceId() {
        String host;
        try {
            host = InetAddress.getLocalHost().getHostName();
        } catch (Exception ignored) {
            host = "unknown";
        }
        if (host == null || host.isBlank()) {
            host = "unknown";
        }
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        this.id = host + "-" + suffix;
    }

    public String get() {
        return id;
    }
}
