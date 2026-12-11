/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.ir;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonMappingException;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

final class OrderedCasesDeserializer extends JsonDeserializer<Map<String, NodeDefinition>> {
    @Override
    public Map<String, NodeDefinition> deserialize(JsonParser parser, DeserializationContext context) throws IOException {
        if (!parser.isExpectedStartObjectToken()) {
            throw JsonMappingException.from(parser, "SWITCH cases must be an object");
        }
        Map<String, NodeDefinition> cases = new LinkedHashMap<>();
        while (parser.nextToken() != JsonToken.END_OBJECT) {
            String key = parser.currentName();
            parser.nextToken();
            if (cases.containsKey(key)) {
                throw JsonMappingException.from(parser, "Duplicate SWITCH case key");
            }
            cases.put(key, context.readValue(parser, NodeDefinition.class));
        }
        return cases;
    }
}
