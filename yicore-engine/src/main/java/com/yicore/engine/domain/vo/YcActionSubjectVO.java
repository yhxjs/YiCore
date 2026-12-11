/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain.vo;

import lombok.Data;

import java.util.List;
@Data
public class YcActionSubjectVO {

    private String code;
    private String name;
    private String type;
    private String icon;
    private String desc;
    private List<YcActionMethodVO> actions;
}
