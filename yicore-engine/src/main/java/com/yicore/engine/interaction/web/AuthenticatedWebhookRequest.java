/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.web;

import java.util.Objects;

public record AuthenticatedWebhookRequest<T>(T body, WebhookRequestContext context) {

    public AuthenticatedWebhookRequest {
        Objects.requireNonNull(body, "body");
        Objects.requireNonNull(context, "context");
    }
}
