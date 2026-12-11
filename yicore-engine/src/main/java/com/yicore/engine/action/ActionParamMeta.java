/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.action;

import lombok.Data;

import java.util.List;

@Data
public class ActionParamMeta {

    private String name;
    private String label;
    private String type;
    private boolean required;
    private List<String> enumOptions;
    private String defaultValue;
    private String desc;
}
