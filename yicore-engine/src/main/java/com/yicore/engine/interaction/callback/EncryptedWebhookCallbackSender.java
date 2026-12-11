/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.callback;

import com.yicore.engine.execute.CallbackPayload;
import com.yicore.engine.interaction.web.WebhookRequestContext;

public interface EncryptedWebhookCallbackSender {

    enum CallbackDeliveryOutcome {
        DELIVERED,
        RETRYABLE,
        PERMANENT
    }

    record CallbackAttemptResult(
            CallbackDeliveryOutcome outcome,
            Integer httpStatus,
            String errorCode,
            String errorMessage) {
    }

    CallbackAttemptResult sendOnce(
            WebhookRequestContext context,
            String callbackPath,
            CallbackPayload payload,
            Long execId,
            String deliveryKey);
}
