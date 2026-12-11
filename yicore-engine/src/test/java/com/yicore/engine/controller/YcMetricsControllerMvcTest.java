/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.controller;

import com.yicore.engine.domain.dto.YcMetricsQueryDTO;
import com.yicore.engine.service.YcMetricsService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class YcMetricsControllerMvcTest {

    @Test
    void offsetAndUtcQueryTimesResolveToTheSameInstant() throws Exception {
        YcMetricsService service = mock(YcMetricsService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new YcMetricsController(service)).build();

        mvc.perform(get("/api/engine/metrics/overview")
                        .param("startTime", "2026-09-25T08:00:00+08:00")
                        .param("endTime", "2026-09-25T09:00:00+08:00"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/engine/metrics/overview")
                        .param("startTime", "2026-09-25T00:00:00Z")
                        .param("endTime", "2026-09-25T01:00:00Z"))
                .andExpect(status().isOk());

        ArgumentCaptor<YcMetricsQueryDTO> queries = ArgumentCaptor.forClass(YcMetricsQueryDTO.class);
        verify(service, times(2)).overview(queries.capture());
        for (YcMetricsQueryDTO query : queries.getAllValues()) {
            assertEquals(Instant.parse("2026-09-25T00:00:00Z"), query.getStartTime().toInstant());
            assertEquals(Instant.parse("2026-09-25T01:00:00Z"), query.getEndTime().toInstant());
        }
    }

    @Test
    void offsetlessQueryTimeIsRejected() throws Exception {
        YcMetricsService service = mock(YcMetricsService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new YcMetricsController(service)).build();

        mvc.perform(get("/api/engine/metrics/overview")
                        .param("startTime", "2026-09-25T00:00:00")
                        .param("endTime", "2026-09-25T01:00:00"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(service);
    }
}
