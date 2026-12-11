/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.controller;

import com.yicore.common.web.R;
import com.yicore.engine.domain.vo.YcBizExecuteResultVO;
import com.yicore.engine.interaction.web.EncryptedBody;
import com.yicore.engine.interaction.web.EncryptedWebhook;
import com.yicore.engine.interaction.web.InteractionRequestAttributes;
import com.yicore.engine.interaction.web.WebhookRequestContext;
import com.yicore.engine.interaction.web.YcWebhookExecuteRequest;
import com.yicore.engine.service.YcBizExecuteService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Webhook 触发")
@RestController
@RequestMapping("/api/webhook")
@RequiredArgsConstructor
public class YcWebhookController {

    private final YcBizExecuteService ycBizExecuteService;

    @Operation(summary = "Webhook 入站触发")
    @EncryptedWebhook
    @PostMapping("/trigger")
    public R<YcBizExecuteResultVO> trigger(
            @Parameter(hidden = true) @EncryptedBody YcWebhookExecuteRequest request,
            @RequestAttribute(InteractionRequestAttributes.CONTEXT)
            WebhookRequestContext context) {
        return R.ok(ycBizExecuteService.runWebhook(request, context));
    }
}
