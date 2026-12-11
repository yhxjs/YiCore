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

/** 业务应用网关，由 GatewayClient 主动注册。 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface ActionSubject {

    /** 与网关注册配置一致的全局唯一编码。 */
    String code();

    String name();

    /** 筛选分类，例如 NOTIFY 或 PAY。 */
    String type();

    /** 图标 URL 或内置图标键。 */
    String icon() default "";

    String desc() default "";
}
