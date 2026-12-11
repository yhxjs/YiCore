/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.api.action;

import org.junit.jupiter.api.Test;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ActionSubjectTest {

    @Test
    void retentionIsRuntime() {
        Retention retention = ActionSubject.class.getAnnotation(Retention.class);
        assertNotNull(retention);
        assertEquals(RetentionPolicy.RUNTIME, retention.value());
    }

    @Test
    void targetIsType() {
        Target target = ActionSubject.class.getAnnotation(Target.class);
        assertNotNull(target);
        assertEquals(1, target.value().length);
        assertEquals(ElementType.TYPE, target.value()[0]);
    }

    @Test
    void isDocumented() {
        assertTrue(ActionSubject.class.isAnnotationPresent(java.lang.annotation.Documented.class));
    }

    @Test
    void readsAnnotationAttributes() {
        ActionSubject annotation = NotifySubject.class.getAnnotation(ActionSubject.class);
        assertNotNull(annotation);
        assertEquals("notify", annotation.code());
        assertEquals("通知", annotation.name());
        assertEquals("NOTIFY", annotation.type());
        assertEquals("bell", annotation.icon());
        assertEquals("发送通知", annotation.desc());
    }

    @Test
    void iconAndDescDefaultToEmpty() {
        ActionSubject annotation = MinimalSubject.class.getAnnotation(ActionSubject.class);
        assertNotNull(annotation);
        assertEquals("", annotation.icon());
        assertEquals("", annotation.desc());
    }

    @ActionSubject(code = "notify", name = "通知", type = "NOTIFY", icon = "bell", desc = "发送通知")
    static class NotifySubject {
    }

    @ActionSubject(code = "minimal", name = "最小", type = "UTIL")
    static class MinimalSubject {
    }
}
