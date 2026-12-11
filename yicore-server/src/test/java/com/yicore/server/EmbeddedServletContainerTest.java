/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server;

import org.junit.jupiter.api.Test;
import org.springframework.util.ClassUtils;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EmbeddedServletContainerTest {

    private final ClassLoader classLoader = getClass().getClassLoader();

    @Test
    void serverUsesJettyWithoutTomcatOrUndertowOnTheClasspath() {
        assertTrue(ClassUtils.isPresent("org.eclipse.jetty.server.Server", classLoader));
        assertFalse(ClassUtils.isPresent("org.apache.catalina.startup.Tomcat", classLoader));
        assertFalse(ClassUtils.isPresent("io.undertow.Undertow", classLoader));
    }
}
