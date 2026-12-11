/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.controller;

import com.yicore.common.security.RequirePermission;

import com.yicore.common.web.R;
import com.yicore.engine.domain.vo.YcExecutionJobVO;
import com.yicore.engine.execute.job.ExecutionJobOperationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "异步执行任务")
@RestController
@RequestMapping("/api/execution-jobs")
@RequiredArgsConstructor
@RequirePermission("job:read")
public class YcExecutionJobController {

    private final ExecutionJobOperationService operations;

    @Operation(summary = "查询异步执行任务")
    @GetMapping("/{execId}")
    public R<YcExecutionJobVO> query(@PathVariable("execId") Long execId) {
        return R.ok(operations.query(execId));
    }

    @Operation(summary = "取消排队中的异步执行任务")
    @PostMapping("/{execId}/cancel")
    @RequirePermission("job:manage")
    public R<YcExecutionJobVO> cancel(@PathVariable("execId") Long execId) {
        return R.ok(operations.cancel(execId));
    }

    @Operation(summary = "重新入队死信异步执行任务")
    @PostMapping("/{execId}/requeue")
    @RequirePermission("job:manage")
    public R<YcExecutionJobVO> requeue(@PathVariable("execId") Long execId) {
        return R.ok(operations.requeueDeadLetter(execId));
    }
}
