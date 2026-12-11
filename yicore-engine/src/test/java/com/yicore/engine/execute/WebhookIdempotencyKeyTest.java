/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class WebhookIdempotencyKeyTest {

    private static final String EXPECTED =
            "49745c8b1d6ef7debdcc0ff50734db3f945a4a0af797f4736272add0525f4c43";

    @Test
    void storageKeyIsAStableConsumerScopedDigest() {
        assertEquals(EXPECTED,
                WebhookIdempotencyKey.storageKey(1L, "consumer-a", " same-order "));
        assertNotEquals(EXPECTED,
                WebhookIdempotencyKey.storageKey(1L, "consumer-b", "same-order"));
        assertNotEquals(EXPECTED, WebhookIdempotencyKey.storageKey(2L, "consumer-a", "same-order"));
        assertNull(WebhookIdempotencyKey.storageKey(1L, "consumer-a", " "));
    }

    @Test
    void logReferenceNeverReturnsNonDigestMaterial() {
        assertEquals("49745c8b1d6e", WebhookIdempotencyKey.reference(EXPECTED));
        assertEquals("invalid",
                WebhookIdempotencyKey.reference("customer-order-sensitive"));
    }
}
