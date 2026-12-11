/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.controller;

import com.yicore.common.security.RequirePermission;

import com.yicore.common.web.R;
import com.yicore.engine.domain.dto.YcJobTriggerDTO;
import com.yicore.engine.domain.vo.YcJobTriggerVO;
import com.yicore.engine.service.YcJobTriggerService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@Tag(name = "定时触发配置")
@RestController
@RequestMapping("/api/engine/job-trigger")
@RequiredArgsConstructor
@RequirePermission("job:read")
public class YcJobTriggerController {

    private final YcJobTriggerService ycJobTriggerService;

    @Operation(summary = "触发配置列表")
    @GetMapping("/list")
    public R<List<YcJobTriggerVO>> list(@RequestParam(value = "jobKey", required = false) String jobKey) {
        return R.ok(ycJobTriggerService.list(jobKey));
    }

    @Operation(summary = "触发配置详情")
    @GetMapping("/{id}")
    public R<YcJobTriggerVO> get(@PathVariable("id") Long id) {
        return R.ok(ycJobTriggerService.getById(id));
    }

    @Operation(summary = "新增或更新触发配置")
    @PostMapping("/save")
    @RequirePermission("job:manage")
    public R<Map<String, String>> save(@RequestBody @Valid YcJobTriggerDTO dto) {
        Long id = ycJobTriggerService.save(dto);
        return R.ok(Map.of("id", String.valueOf(id)));
    }

    @Operation(summary = "暂停")
    @PostMapping("/{id}/pause")
    @RequirePermission("job:manage")
    public R<Void> pause(@PathVariable("id") Long id) {
        ycJobTriggerService.pause(id);
        return R.ok();
    }

    @Operation(summary = "恢复")
    @PostMapping("/{id}/resume")
    @RequirePermission("job:manage")
    public R<Void> resume(@PathVariable("id") Long id) {
        ycJobTriggerService.resume(id);
        return R.ok();
    }

    @Operation(summary = "删除（软删）")
    @DeleteMapping("/{id}")
    @RequirePermission("job:manage")
    public R<Void> delete(@PathVariable("id") Long id) {
        ycJobTriggerService.delete(id);
        return R.ok();
    }

    @Operation(summary = "重试 XXL 反向同步")
    @PostMapping("/{id}/retry-sync")
    @RequirePermission("job:manage")
    public R<Void> retrySync(@PathVariable("id") Long id) {
        ycJobTriggerService.retrySync(id);
        return R.ok();
    }
}
