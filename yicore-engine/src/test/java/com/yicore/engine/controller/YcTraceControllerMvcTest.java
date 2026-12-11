/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.controller;

import com.yicore.engine.domain.dto.YcTraceQueryDTO;
import com.yicore.engine.domain.dto.YcTraceSummaryQueryDTO;
import com.yicore.engine.service.YcTraceService;
import com.yicore.engine.domain.vo.YcTraceDetailVO;
import com.yicore.engine.domain.vo.YcTraceSummaryVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class YcTraceControllerMvcTest {

    private final YcTraceService service = mock(YcTraceService.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new YcTraceController(service)).build();
    }

    @Test
    void listBindsOffsetTimeQueryParametersToAbsoluteInstants() throws Exception {
        mvc.perform(get("/api/engine/trace/list")
                        .param("startTimeFrom", "2026-09-25T08:00:00+08:00")
                        .param("startTimeTo", "2026-09-25T09:00:00+08:00")
                        .param("current", "1")
                        .param("size", "20"))
                .andExpect(status().isOk());

        ArgumentCaptor<YcTraceQueryDTO> query =
                ArgumentCaptor.forClass(YcTraceQueryDTO.class);
        verify(service).list(query.capture());
        assertEquals(Instant.parse("2026-09-25T00:00:00Z"),
                query.getValue().getStartTimeFrom().toInstant());
        assertEquals(Instant.parse("2026-09-25T01:00:00Z"),
                query.getValue().getStartTimeTo().toInstant());
    }

    @Test
    void summaryBindsUtcTimeQueryParametersToTheSameAbsoluteInstants() throws Exception {
        YcTraceSummaryVO summary = new YcTraceSummaryVO();
        summary.setTotalCount(12L);
        when(service.summary(any())).thenReturn(summary);
        mvc.perform(get("/api/engine/trace/summary")
                        .param("startTimeFrom", "2026-09-25T00:00:00Z")
                        .param("startTimeTo", "2026-09-25T01:00:00Z"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalCount").value(12));

        ArgumentCaptor<YcTraceSummaryQueryDTO> query =
                ArgumentCaptor.forClass(YcTraceSummaryQueryDTO.class);
        verify(service).summary(query.capture());
        assertEquals(Instant.parse("2026-09-25T00:00:00Z"),
                query.getValue().getStartTimeFrom().toInstant());
        assertEquals(Instant.parse("2026-09-25T01:00:00Z"),
                query.getValue().getStartTimeTo().toInstant());
    }

    @Test
    void listRejectsTimeWithoutAnOffset() throws Exception {
        mvc.perform(get("/api/engine/trace/list")
                        .param("startTimeFrom", "2026-09-25T08:00:00")
                        .param("startTimeTo", "2026-09-25T09:00:00"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(service);
    }

    @Test
    void detailBindsStepCursorAndSerializesPageMetadata() throws Exception {
        YcTraceDetailVO detail = new YcTraceDetailVO();
        detail.setStepTotal(101);
        detail.setHasMore(true);
        when(service.getByTraceId("trace-41", 100)).thenReturn(detail);

        mvc.perform(get("/api/engine/trace/trace-41")
                        .param("afterStepOrder", "100"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.stepTotal").value(101))
                .andExpect(jsonPath("$.data.hasMore").value(true));

        verify(service).getByTraceId("trace-41", 100);
    }
}
