/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.action;

import lombok.Data;

import java.util.Map;

@Data
public class ActionSubjectMeta {

    private String code;
    private String name;
    private String type;
    private String icon;
    private String desc;
    /** 动作映射，保持插入序 */
    private Map<String, ActionMethodMeta> actions;
}
