/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute;

import com.yicore.engine.mapper.YcWebhookIdempotencyMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DbYcIdempotencyCleanupTest {
    @Test
    void drainsMultipleBatchesAndStopsAtTheFirstPartialBatch() {
        var mapper = mock(YcWebhookIdempotencyMapper.class);
        when(mapper.deleteExpired()).thenReturn(1000, 1000, 37);
        assertEquals(2037, new DbYcIdempotencyStore(mapper).cleanupExpired());
        verify(mapper, times(3)).deleteExpired();
    }

    @Test
    void boundsEachScheduledRoundEvenWhileTheBacklogKeepsGrowing() {
        var mapper = mock(YcWebhookIdempotencyMapper.class);
        when(mapper.deleteExpired()).thenReturn(1000);
        var store = new DbYcIdempotencyStore(mapper);
        assertEquals(100_000, store.cleanupExpired());
        assertEquals(100_000, store.cleanupExpired());
        verify(mapper, times(200)).deleteExpired();
    }

    @Test
    void reportsAlreadyCommittedProgressWhenALaterBatchFails() {
        var mapper = mock(YcWebhookIdempotencyMapper.class);
        when(mapper.deleteExpired()).thenReturn(1000).thenThrow(new IllegalStateException("database unavailable"));
        assertEquals(1000, new DbYcIdempotencyStore(mapper).cleanupExpired());
        verify(mapper, times(2)).deleteExpired();
    }
}
