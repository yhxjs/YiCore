/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.action;

import lombok.Data;
import com.yicore.api.gateway.GatewayActionContract;
import com.yicore.api.gateway.GatewayProtocol;

import java.util.List;

@Data
public class ActionMethodMeta {

    private String code;
    private String name;
    private String desc;
    private boolean voidReturn;
    private List<ActionParamMeta> params;

    public String contractHash() {
        return GatewayActionContract.hash(new GatewayProtocol.Action(code, "", "", voidReturn,
                params.stream().map(p -> new GatewayProtocol.Param(p.getName(), "", p.getType(),
                        p.isRequired(), p.getEnumOptions(), p.getDefaultValue(), "")).toList()));
    }
}
