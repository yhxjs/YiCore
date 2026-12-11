/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.controller;

import com.yicore.common.security.RequirePermission;

import com.yicore.common.web.R;
import com.yicore.engine.domain.dto.YcMetricsQueryDTO;
import com.yicore.engine.domain.vo.YcMetricsChainTopVO;
import com.yicore.engine.domain.vo.YcMetricsNodeTopVO;
import com.yicore.engine.domain.vo.YcMetricsOverviewVO;
import com.yicore.engine.domain.vo.YcMetricsTrendPointVO;
import com.yicore.engine.domain.vo.YcDecisionRuleMetricVO;
import com.yicore.engine.service.YcMetricsService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "执行指标")
@RestController
@RequestMapping("/api/engine/metrics")
@RequiredArgsConstructor
@RequirePermission("metrics:read")
public class YcMetricsController {

    private final YcMetricsService ycMetricsService;

    @Operation(summary = "总览：调用量/成功率/分位")
    @GetMapping("/overview")
    public R<YcMetricsOverviewVO> overview(@ParameterObject YcMetricsQueryDTO query) {
        return R.ok(ycMetricsService.overview(query));
    }

    @Operation(summary = "趋势：按时间桶的调用量与成功率")
    @GetMapping("/trend")
    public R<List<YcMetricsTrendPointVO>> trend(@ParameterObject YcMetricsQueryDTO query) {
        return R.ok(ycMetricsService.trend(query));
    }

    @Operation(summary = "链热点 TopN")
    @GetMapping("/chain-top")
    public R<List<YcMetricsChainTopVO>> chainTop(@ParameterObject YcMetricsQueryDTO query) {
        return R.ok(ycMetricsService.chainTop(query));
    }

    @Operation(summary = "节点热点 TopN")
    @GetMapping("/node-top")
    public R<List<YcMetricsNodeTopVO>> nodeTop(@ParameterObject YcMetricsQueryDTO query) {
        return R.ok(ycMetricsService.nodeTop(query));
    }

    @Operation(summary = "规则命中：按版本统计命中次数、命中率和结果分布")
    @GetMapping("/decision-rules")
    public R<List<YcDecisionRuleMetricVO>> decisionRules(@ParameterObject YcMetricsQueryDTO query) {
        return R.ok(ycMetricsService.decisionRules(query));
    }
}
