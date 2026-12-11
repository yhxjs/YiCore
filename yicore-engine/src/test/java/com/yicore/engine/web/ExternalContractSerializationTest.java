/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.controller.YcJobTriggerController;
import com.yicore.engine.domain.dto.YcJobTriggerDTO;
import com.yicore.engine.domain.vo.YcExecLogVO;
import com.yicore.engine.domain.vo.YcExecStepVO;
import com.yicore.engine.domain.vo.YcScriptVO;
import com.yicore.engine.execute.CallbackPayload;
import com.yicore.engine.interaction.config.InteractionConsumerView;
import com.yicore.engine.interaction.crypto.InteractionCryptoSuite;
import com.yicore.engine.service.YcJobTriggerService;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ExternalContractSerializationTest {

    private static final long SNOWFLAKE_ID = 2_094_135_910_020_898_816L;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void serializesExternalIdentifiersAsStringsWithoutChangingNumericMeasurements() throws Exception {
        var chain = new com.yicore.engine.flow.FlowModels.Summary(
                Long.toString(SNOWFLAKE_ID), "orders", "Orders", 1L, 1, java.util.Set.of("read"));
        YcScriptVO script = new YcScriptVO();
        script.setId(SNOWFLAKE_ID);
        YcExecLogVO log = new YcExecLogVO();
        log.setId(SNOWFLAKE_ID);
        log.setDurationMs(12L);
        YcExecStepVO step = new YcExecStepVO();
        step.setId(SNOWFLAKE_ID);
        step.setExecId(SNOWFLAKE_ID);
        InteractionConsumerView consumer = new InteractionConsumerView();
        consumer.setId(SNOWFLAKE_ID);
        consumer.setCryptoSuite(InteractionCryptoSuite.RSA_AES);
        CallbackPayload callback = new CallbackPayload();
        callback.setExecId(SNOWFLAKE_ID);
        YcJobTriggerService jobs = mock(YcJobTriggerService.class);
        YcJobTriggerDTO request = new YcJobTriggerDTO();
        when(jobs.save(request)).thenReturn(SNOWFLAKE_ID);

        assertStringField(chain, "id");
        assertStringField(script, "id");
        assertStringField(log, "id");
        assertStringField(step, "id");
        assertStringField(step, "execId");
        assertStringField(consumer, "id");
        assertStringField(callback, "execId");
        assertStringField(new YcJobTriggerController(jobs).save(request).getData(), "id");
        JsonNode logJson = objectMapper.readTree(objectMapper.writeValueAsString(log));
        assertTrue(logJson.get("durationMs").isNumber());
    }

    private void assertStringField(Object value, String field) throws Exception {
        JsonNode node = objectMapper.readTree(objectMapper.writeValueAsString(value)).get(field);
        assertTrue(node.isTextual(), () -> field + " must be serialized as a string");
        assertTrue(node.textValue().equals(String.valueOf(SNOWFLAKE_ID)));
    }
}
