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
import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ActionMethodTest {

    @Test
    void retentionIsRuntime() {
        Retention retention = ActionMethod.class.getAnnotation(Retention.class);
        assertNotNull(retention);
        assertEquals(RetentionPolicy.RUNTIME, retention.value());
    }

    @Test
    void targetIsMethod() {
        Target target = ActionMethod.class.getAnnotation(Target.class);
        assertNotNull(target);
        assertEquals(1, target.value().length);
        assertEquals(ElementType.METHOD, target.value()[0]);
    }

    @Test
    void isDocumented() {
        assertTrue(ActionMethod.class.isAnnotationPresent(java.lang.annotation.Documented.class));
    }

    @Test
    void readsAnnotationAttributes() throws Exception {
        Method method = SampleAction.class.getMethod("echo", String.class);
        ActionMethod annotation = method.getAnnotation(ActionMethod.class);
        assertNotNull(annotation);
        assertEquals("echo", annotation.code());
        assertEquals("回显", annotation.name());
        assertEquals("原样返回输入", annotation.desc());
    }

    @Test
    void descDefaultsToEmpty() throws Exception {
        Method method = SampleAction.class.getMethod("ping");
        ActionMethod annotation = method.getAnnotation(ActionMethod.class);
        assertNotNull(annotation);
        assertEquals("", annotation.desc());
    }

    @SuppressWarnings("unused")
    static class SampleAction {
        @ActionMethod(code = "echo", name = "回显", desc = "原样返回输入")
        public String echo(String input) {
            return input;
        }

        @ActionMethod(code = "ping", name = "心跳")
        public String ping() {
            return "pong";
        }
    }
}
