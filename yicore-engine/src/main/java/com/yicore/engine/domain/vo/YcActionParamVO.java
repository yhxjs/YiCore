/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain.vo;

import lombok.Data;

import java.util.List;
@Data
public class YcActionParamVO {

    private String name;
    private String label;
    private String type;
    private Boolean required;
    private List<String> enumOptions;
    private String defaultValue;
    private String desc;
}
