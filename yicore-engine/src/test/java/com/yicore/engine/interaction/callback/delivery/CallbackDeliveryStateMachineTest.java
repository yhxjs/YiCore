/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.callback.delivery;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CallbackDeliveryStateMachineTest {

    private final CallbackDeliveryStateMachine machine =
            new CallbackDeliveryStateMachine();

    @ParameterizedTest
    @CsvSource({
            "PENDING,IN_FLIGHT",
            "IN_FLIGHT,PENDING",
            "IN_FLIGHT,DELIVERED",
            "IN_FLIGHT,DEAD_LETTER",
            "DEAD_LETTER,PENDING"
    })
    void acceptsDefinedTransitions(
            CallbackDeliveryStatus from,
            CallbackDeliveryStatus to) {
        assertDoesNotThrow(() -> machine.require(from, to));
    }

    @ParameterizedTest
    @CsvSource({
            "PENDING,DELIVERED",
            "PENDING,DEAD_LETTER",
            "DELIVERED,PENDING",
            "DELIVERED,IN_FLIGHT",
            "DEAD_LETTER,DELIVERED"
    })
    void rejectsUndefinedTransitions(
            CallbackDeliveryStatus from,
            CallbackDeliveryStatus to) {
        assertThrows(IllegalStateException.class, () -> machine.require(from, to));
    }
}
