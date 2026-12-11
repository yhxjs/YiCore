/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.api.action;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 动作参数的表单元数据。 */
@Target(ElementType.PARAMETER)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface ActionParam {

    /** 写入 .data.params 的稳定参数键。 */
    String name();

    String label();

    /** string、number、boolean 或 json。 */
    String type() default "string";

    boolean required() default false;

    /** 空数组表示不限制为枚举。 */
    String[] enumOptions() default {};

    /** 序列化后的默认值；空字符串表示未配置。 */
    String defaultValue() default "";

    String desc() default "";
}
