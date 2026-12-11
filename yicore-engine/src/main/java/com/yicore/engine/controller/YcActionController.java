/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.controller;

import com.yicore.common.security.RequirePermission;

import com.yicore.common.web.R;
import com.yicore.engine.action.ActionMethodMeta;
import com.yicore.engine.action.ActionParamMeta;
import com.yicore.engine.action.ActionRegistry;
import com.yicore.engine.action.ActionSubjectMeta;
import com.yicore.engine.domain.vo.YcActionMethodVO;
import com.yicore.engine.domain.vo.YcActionParamVO;
import com.yicore.engine.domain.vo.YcActionSubjectVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;

@Tag(name = "触发动作")
@RestController
@RequestMapping("/api/engine/action")
@RequiredArgsConstructor
@RequirePermission("component:read")
public class YcActionController {

    private final ActionRegistry actionRegistry;

    @Operation(summary = "已授权注册的业务网关及动作")
    @GetMapping("/subjects")
    public R<List<YcActionSubjectVO>> subjects() {
        List<YcActionSubjectVO> list = new ArrayList<>();
        for (ActionSubjectMeta s : actionRegistry.listSubjects()) {
            YcActionSubjectVO vo = new YcActionSubjectVO();
            vo.setCode(s.getCode());
            vo.setName(s.getName());
            vo.setType(s.getType());
            vo.setIcon(s.getIcon());
            vo.setDesc(s.getDesc());
            List<YcActionMethodVO> actions = new ArrayList<>();
            for (ActionMethodMeta a : s.getActions().values()) {
                YcActionMethodVO av = new YcActionMethodVO();
                av.setCode(a.getCode());
                av.setName(a.getName());
                av.setDesc(a.getDesc());
                List<YcActionParamVO> params = new ArrayList<>();
                for (ActionParamMeta p : a.getParams()) {
                    YcActionParamVO pv = new YcActionParamVO();
                    pv.setName(p.getName());
                    pv.setLabel(p.getLabel());
                    pv.setType(p.getType());
                    pv.setRequired(p.isRequired());
                    pv.setEnumOptions(p.getEnumOptions());
                    pv.setDefaultValue(p.getDefaultValue());
                    pv.setDesc(p.getDesc());
                    params.add(pv);
                }
                av.setParams(params);
                actions.add(av);
            }
            vo.setActions(actions);
            list.add(vo);
        }
        return R.ok(list);
    }
}
