/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain.vo;

import lombok.Data;
@Data
public class YcComponentVO {
    private String nodeId;
    private String nodeName;

    /** 来源：java */
    private String source;
    private String type;

    /** 1启用 0停用 */
    private Integer enable;

    private java.util.Map<String, Object> configSchema;

    private boolean authoring;

}
