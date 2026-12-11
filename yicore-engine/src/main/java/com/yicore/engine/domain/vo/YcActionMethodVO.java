/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain.vo;

import lombok.Data;

import java.util.List;
@Data
public class YcActionMethodVO {

    private String code;
    private String name;
    private String desc;
    private List<YcActionParamVO> params;
}
