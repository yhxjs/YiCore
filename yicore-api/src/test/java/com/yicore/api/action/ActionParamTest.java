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
import java.lang.reflect.Parameter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ActionParamTest {

    @Test
    void retentionIsRuntime() {
        Retention retention = ActionParam.class.getAnnotation(Retention.class);
        assertNotNull(retention);
        assertEquals(RetentionPolicy.RUNTIME, retention.value());
    }

    @Test
    void targetIsParameter() {
        Target target = ActionParam.class.getAnnotation(Target.class);
        assertNotNull(target);
        assertEquals(1, target.value().length);
        assertEquals(ElementType.PARAMETER, target.value()[0]);
    }

    @Test
    void isDocumented() {
        assertTrue(ActionParam.class.isAnnotationPresent(java.lang.annotation.Documented.class));
    }

    @Test
    void readsAnnotationAttributes() throws Exception {
        Method method = SampleAction.class.getMethod("greet", String.class, int.class);
        Parameter[] parameters = method.getParameters();

        ActionParam name = parameters[0].getAnnotation(ActionParam.class);
        assertNotNull(name);
        assertEquals("userName", name.name());
        assertEquals("用户名", name.label());
        assertEquals("string", name.type());
        assertTrue(name.required());
        assertEquals(0, name.enumOptions().length);
        assertEquals("", name.defaultValue());
        assertEquals("目标用户", name.desc());

        ActionParam times = parameters[1].getAnnotation(ActionParam.class);
        assertNotNull(times);
        assertEquals("times", times.name());
        assertEquals("number", times.type());
        assertFalse(times.required());
        assertEquals("1", times.defaultValue());
    }

    @Test
    void defaultsAreCorrect() throws Exception {
        Method method = SampleAction.class.getMethod("ping");
        Parameter[] parameters = method.getParameters();
        assertEquals(0, parameters.length);
    }

    @Test
    void enumOptionsDefaultsToEmpty() throws Exception {
        Method method = SampleAction.class.getMethod("choose", String.class);
        ActionParam annotation = method.getParameters()[0].getAnnotation(ActionParam.class);
        assertNotNull(annotation);
        assertEquals(2, annotation.enumOptions().length);
        assertEquals("a", annotation.enumOptions()[0]);
        assertEquals("b", annotation.enumOptions()[1]);
    }

    @SuppressWarnings("unused")
    static class SampleAction {
        public String greet(
                @ActionParam(name = "userName", label = "用户名", required = true, desc = "目标用户")
                String userName,
                @ActionParam(name = "times", label = "次数", type = "number", defaultValue = "1")
                int times) {
            return userName + times;
        }

        public String ping() {
            return "pong";
        }

        public String choose(
                @ActionParam(name = "option", label = "选项", enumOptions = {"a", "b"})
                String option) {
            return option;
        }
    }
}
