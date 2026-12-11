/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.controller;

import com.yicore.common.security.RequirePermission;

import com.yicore.common.web.R;
import com.yicore.engine.domain.vo.YcCallbackDeliveryVO;
import com.yicore.engine.interaction.callback.delivery.CallbackDeliveryOperationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "回调交付运维")
@RestController
@RequestMapping("/api/callback-deliveries")
@RequirePermission("job:read")
public class YcCallbackDeliveryController {

    private final CallbackDeliveryOperationService operations;

    public YcCallbackDeliveryController(CallbackDeliveryOperationService operations) {
        this.operations = operations;
    }

    @Operation(summary = "按执行 ID 查询回调交付")
    @GetMapping("/by-execution/{execId}")
    public R<YcCallbackDeliveryVO> queryByExecution(@PathVariable("execId") Long execId) {
        return R.ok(operations.queryByExecution(execId));
    }

    @Operation(summary = "重新排队死信回调交付")
    @PostMapping("/{deliveryId}/redrive")
    @RequirePermission("job:manage")
    public R<YcCallbackDeliveryVO> redrive(@PathVariable("deliveryId") Long deliveryId) {
        return R.ok(operations.redrive(deliveryId));
    }
}
