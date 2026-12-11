/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.callback;

import com.yicore.engine.execute.CallbackPayload;
import com.yicore.engine.interaction.callback.delivery.CallbackDeliverySource;
import com.yicore.engine.interaction.web.WebhookRequestContext;

@FunctionalInterface
public interface EncryptedWebhookCallbackDispatcher {

    void dispatch(
            CallbackDeliverySource source,
            WebhookRequestContext context,
            String callbackPath,
            CallbackPayload payload,
            Long execId);
}
