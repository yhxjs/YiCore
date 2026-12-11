/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.callback.delivery;

import java.util.Objects;

public final class CallbackDeliveryStateMachine {

    public void require(
            CallbackDeliveryStatus from,
            CallbackDeliveryStatus to) {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        boolean allowed = switch (from) {
            case PENDING -> to == CallbackDeliveryStatus.IN_FLIGHT;
            case IN_FLIGHT -> to == CallbackDeliveryStatus.PENDING
                    || to == CallbackDeliveryStatus.DELIVERED
                    || to == CallbackDeliveryStatus.DEAD_LETTER;
            case DEAD_LETTER -> to == CallbackDeliveryStatus.PENDING;
            case DELIVERED -> false;
        };
        if (!allowed) {
            throw new IllegalStateException(
                    "illegal callback delivery transition: " + from + " -> " + to);
        }
    }
}
