/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.ir;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.SerializerProvider;

import java.io.IOException;
import java.util.Map;

final class OrderedCasesSerializer extends JsonSerializer<Map<String, NodeDefinition>> {
    @Override
    public void serialize(
            Map<String, NodeDefinition> cases,
            JsonGenerator generator,
            SerializerProvider serializers
    ) throws IOException {
        generator.writeStartObject();
        for (Map.Entry<String, NodeDefinition> entry : cases.entrySet()) {
            generator.writeFieldName(entry.getKey());
            serializers.defaultSerializeValue(entry.getValue(), generator);
        }
        generator.writeEndObject();
    }
}
