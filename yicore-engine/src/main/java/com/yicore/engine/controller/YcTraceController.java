/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.controller;

import com.yicore.common.security.RequirePermission;

import com.yicore.common.web.R;
import com.yicore.common.web.PageResult;
import com.yicore.engine.domain.dto.YcTraceQueryDTO;
import com.yicore.engine.domain.dto.YcTraceSummaryQueryDTO;
import com.yicore.engine.domain.vo.YcExecLogVO;
import com.yicore.engine.domain.vo.YcTraceDetailVO;
import com.yicore.engine.domain.vo.YcTraceSummaryVO;
import com.yicore.engine.service.YcTraceService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "执行轨迹")
@RestController
@RequestMapping("/api/engine/trace")
@RequiredArgsConstructor
@RequirePermission("trace:read")
public class YcTraceController {

    private final YcTraceService ycTraceService;

    @Operation(summary = "轨迹分页列表")
    @GetMapping("/list")
    public R<PageResult<YcExecLogVO>> list(@ParameterObject YcTraceQueryDTO queryDTO) {
        return R.ok(ycTraceService.list(queryDTO));
    }

    @Operation(summary = "轨迹分类汇总")
    @GetMapping("/summary")
    public R<YcTraceSummaryVO> summary(@ParameterObject YcTraceSummaryQueryDTO queryDTO) {
        return R.ok(ycTraceService.summary(queryDTO));
    }

    @Operation(summary = "轨迹详情（主记录 + steps）")
    @GetMapping("/{traceId}")
    public R<YcTraceDetailVO> detail(
            @Parameter(description = "追踪号") @PathVariable("traceId") String traceId,
            @RequestParam(value = "afterStepOrder", required = false) Integer afterStepOrder) {
        return R.ok(ycTraceService.getByTraceId(traceId, afterStepOrder));
    }
}
