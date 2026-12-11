/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.controller;

import com.yicore.common.security.RequirePermission;
import com.yicore.engine.security.ResourceAccessService;

import com.yicore.common.web.R;
import com.yicore.engine.domain.dto.YcDebugRequest;
import com.yicore.engine.domain.vo.YcDebugResultVO;
import com.yicore.engine.service.YcExecuteService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "规则链执行")
@RestController
@RequestMapping("/api/engine/execute")
@RequiredArgsConstructor
@RequirePermission("flow:execute")
public class YcExecuteController {

    private final YcExecuteService ycExecuteService;
    private final ResourceAccessService resourceAccess;
    private com.yicore.engine.trace.BusinessTraceProjection projection;
    @org.springframework.beans.factory.annotation.Autowired
    public void setProjection(com.yicore.engine.trace.BusinessTraceProjection projection) { this.projection = projection; }

    @Operation(summary = "试跑调试")
    @PostMapping("/debug")
    public R<YcDebugResultVO> debug(@RequestBody @Valid YcDebugRequest request) {
        resourceAccess.requireByCode(ResourceAccessService.Type.FLOW, request.getChainName().trim(), "flow:execute");
        var result = ycExecuteService.debug(request);
        if (projection != null) projection.debug(result);
        String chainCode = request.getChainName().trim();
        if (!resourceAccess.allowsByCode(ResourceAccessService.Type.FLOW, chainCode, "trace:internal:read")) {
            result.setSteps(java.util.List.of());
            result.setCompiledHash(null);
            result.setLastEventSequence(null);
        } else if (result.getSteps() != null) {
            result.setSteps(result.getSteps().stream().filter(step -> resourceAccess.allowsByCode(
                    ResourceAccessService.Type.FLOW,
                    step.getChainCode(),
                    "trace:internal:read") && resourceAccess.allowsImplementationStep(step.getChainCode(), step.getChainVersion())).toList());
        }
        if (Boolean.FALSE.equals(result.getSuccess())) result.setMessage("执行失败，请凭轨迹编号联系有权限的开发人员");
        return R.ok(result);
    }

}
