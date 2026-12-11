/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.controller;

import com.yicore.common.security.RequirePermission;

import com.yicore.common.web.R;
import com.yicore.engine.domain.dto.YcComponentTryRunRequest;
import com.yicore.engine.domain.vo.YcComponentTryRunResultVO;
import com.yicore.engine.domain.vo.YcComponentVO;
import com.yicore.engine.service.ComponentTryRunService;
import com.yicore.engine.service.YcComponentQueryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "运行组件清单")
@RestController
@RequestMapping("/api/engine/component")
@RequiredArgsConstructor
@RequirePermission("component:read")
public class YcComponentController {

    private final YcComponentQueryService ycComponentQueryService;
    private final ComponentTryRunService componentTryRunService;

    @Operation(summary = "运行时 Java 组件清单")
    @GetMapping("/list")
    public R<List<YcComponentVO>> list() {
        return R.ok(ycComponentQueryService.list());
    }

    @Operation(summary = "单组件试跑（临时链，不落轨迹）")
    @PostMapping("/try-run")
    @RequirePermission("component:use")
    public R<YcComponentTryRunResultVO> tryRun(@RequestBody @jakarta.validation.Valid YcComponentTryRunRequest request) {
        return R.ok(componentTryRunService.tryRun(request));
    }
}
