/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.trace;

import com.yicore.runtime.contract.FieldSchema;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class NodeDataCaptureTest {
    private final FieldSchema schema = new FieldSchema(Map.of("type", "object", "properties", Map.of(
            "name", Map.of("type", "string"), "privateField", Map.of("type", "string", "x-sensitive", true))));

    @Test void snapshotsRedactedValuesWithoutMutatingExecutionAndKeepsExplicitNull() {
        var capture = new NodeDataCapture(); var values = new LinkedHashMap<String, Object>();
        values.put("name", "Ada"); values.put("privateField", "secret");
        capture.input(schema, values); values.put("name", "changed"); capture.output(schema, null);
        var events = new LinkedHashMap<TraceEventType, Map<String, Object>>(); capture.finish(true, events::put);
        assertEquals(Map.of("name", "Ada", "privateField", "******"), events.get(TraceEventType.NODE_INPUT).get("value"));
        assertEquals("secret", values.get("privateField"));
        assertTrue(events.get(TraceEventType.NODE_OUTPUT).containsKey("value"));
        assertNull(events.get(TraceEventType.NODE_OUTPUT).get("value"));
    }

    @Test void failedAttemptsKeepInputsButNeverPublishStagedOrLateOutputs() {
        var capture = new NodeDataCapture(); capture.input(schema, Map.of("name", "Ada")); capture.output(schema, Map.of("name", "staged"));
        var events = new LinkedHashMap<TraceEventType, Map<String, Object>>(); capture.finish(false, events::put);
        capture.output(schema, Map.of("name", "late")); capture.finish(true, events::put);
        assertEquals(Set.of(TraceEventType.NODE_INPUT), events.keySet());
    }

    @Test void boundsValuesAndDoesNotRecordDataWithoutASchema() {
        var capture = new NodeDataCapture(); capture.input(schema, Map.of("name", "x".repeat(9000))); capture.output(null, "secret");
        var events = new LinkedHashMap<TraceEventType, Map<String, Object>>(); capture.finish(true, events::put);
        assertTrue(events.values().stream().allMatch(value -> value.equals(Map.of("omitted", true))));
    }

    @Test void invalidContainersCannotBypassScalarFieldRedaction() {
        var capture = new NodeDataCapture(); capture.input(schema, Map.of("name", Map.of("undeclared", "secret")));
        var events = new LinkedHashMap<TraceEventType, Map<String, Object>>(); capture.finish(false, events::put);
        assertEquals(Map.of("name", "[UNEXPECTED_OBJECT]"), events.get(TraceEventType.NODE_INPUT).get("value"));
    }
}
