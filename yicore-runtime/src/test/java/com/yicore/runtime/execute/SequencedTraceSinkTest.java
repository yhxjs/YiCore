/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.trace.TraceEvent;
import com.yicore.runtime.trace.TraceEventType;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SequencedTraceSinkTest {
    @Test
    void capsReturnedEventsWithoutStoppingExternalPersistenceOrLosingTerminalEvent() {
        List<TraceEvent> persisted = new ArrayList<>();
        SequencedTraceSink sink = new SequencedTraceSink(persisted::add, 3);
        for (int index = 0; index < 4; index++) {
            sink.accept(event(TraceEventType.NODE_STARTED));
        }
        sink.accept(event(TraceEventType.CHAIN_FINISHED));

        assertEquals(List.of(1L, 2L, 5L), sink.events().stream()
                .map(TraceEvent::sequence).toList());
        assertEquals(5, persisted.size());
        assertTrue(sink.truncated());
    }

    private static TraceEvent event(TraceEventType type) {
        return new TraceEvent(0, type, "trace-1", "orders", "1", null,
                Instant.EPOCH, 0, 0, Map.of(), null);
    }
}
