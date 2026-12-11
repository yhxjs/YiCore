/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.callback.delivery;

import com.yicore.engine.execute.CallbackPayload;
import com.yicore.engine.interaction.config.InteractionTargetValidator;
import com.yicore.engine.interaction.web.WebhookRequestContext;

import java.util.Objects;

public record CallbackDeliveryEnvelope(
        WebhookRequestContext context,
        String callbackPath,
        CallbackPayload payload) {

    public CallbackDeliveryEnvelope {
        context = Objects.requireNonNull(context, "context");
        callbackPath = InteractionTargetValidator.validatePath(callbackPath);
        payload = Objects.requireNonNull(payload, "payload");
    }
}
