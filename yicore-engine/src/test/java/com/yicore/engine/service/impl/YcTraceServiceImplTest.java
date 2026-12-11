/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.service.impl;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.yicore.common.web.PageResult;
import com.yicore.engine.domain.dto.TraceAttentionType;
import com.yicore.engine.domain.dto.TraceSortMode;
import com.yicore.engine.domain.dto.YcTraceQueryDTO;
import com.yicore.engine.domain.dto.YcTraceSummaryAgg;
import com.yicore.engine.domain.dto.YcTraceSummaryQueryDTO;
import com.yicore.engine.domain.po.YcExecLog;
import com.yicore.engine.domain.po.YcExecStep;
import com.yicore.engine.domain.vo.YcExecLogVO;
import com.yicore.engine.domain.vo.YcTraceDetailVO;
import com.yicore.engine.domain.vo.YcTraceSummaryVO;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.mapper.YcExecLogMapper;
import com.yicore.engine.mapper.YcExecStepMapper;
import com.yicore.engine.runtime.registry.PublishedArtifactLoader;
import com.yicore.engine.security.ResourceAccessService.Type;
import com.yicore.engine.trace.TraceWorkspaceProperties;
import com.yicore.engine.trace.UnknownTraceReconciler;
import com.yicore.runtime.ir.ExecutionLimits;
import com.yicore.runtime.ir.IrDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.apache.ibatis.builder.MapperBuilderAssistant;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class YcTraceServiceImplTest {
    @Test
    void listReusesPinnedSnapshotsAndPermissionsOnlyWithinEachRequest() throws Exception {
        var logs = mock(YcExecLogMapper.class);
        var access = com.yicore.engine.security.ResourceAccessTestSupport.allowAll();
        var jdbc = mock(org.springframework.jdbc.core.JdbcTemplate.class);
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var projection = new com.yicore.engine.trace.BusinessTraceProjection(jdbc, json);
        for (int version = 1; version <= 2; version++) {
            String sensitive = version == 1 ? "secret" : "visible";
            var schema = java.util.Map.of("type", "object", "properties", java.util.Map.of(
                    "secret", java.util.Map.of("type", "string", "x-sensitive", sensitive.equals("secret")),
                    "visible", java.util.Map.of("type", "string", "x-sensitive", sensitive.equals("visible"))));
            var document = json.convertValue(java.util.Map.of("documentVersion", "2.0", "inputSchema", schema,
                    "outputSchema", schema, "nodes", List.of(), "edges", List.of()), com.yicore.engine.flow.FlowDocument.class);
            org.mockito.Mockito.doReturn(List.of(new com.yicore.engine.trace.BusinessTraceProjection.Snapshot(document, java.util.Map.of())))
                    .when(jdbc).query(org.mockito.ArgumentMatchers.anyString(), any(org.springframework.jdbc.core.RowMapper.class), eq("orders"), eq(version));
        }
        var records = IntStream.range(0, 30).mapToObj(index -> {
            var record = new YcExecLog(); record.setChainName(index < 20 ? "orders" : "legacy");
            record.setChainVersion(index % 2 == 0 ? "1" : "2"); record.setCompiledHash("internal-hash");
            record.setRequestJson("{\"secret\":\"private\",\"visible\":\"public\"}");
            record.setResponseJson("{\"output\":{\"secret\":\"private\",\"visible\":\"public\"}}");
            return record;
        }).toList();
        var page = new Page<YcExecLog>(1, 30); page.setRecords(records); page.setTotal(30);
        when(logs.selectTracePage(any(), any(), eq(500L), any())).thenReturn(page);
        var service = new YcTraceServiceImpl(logs, mock(YcExecStepMapper.class), mock(UnknownTraceReconciler.class), traceProperties(500), access);
        service.setBusinessTrace(projection);

        for (int request = 1; request <= 2; request++) {
            when(access.allowsByCode(Type.FLOW, "orders", "trace:internal:read")).thenReturn(request == 1);
            when(access.allowsByCode(Type.FLOW, "legacy", "trace:internal:read")).thenReturn(request == 1);
            var result = service.list(new YcTraceQueryDTO()).getList();
            for (int index = 0; index < result.size(); index++) {
                var row = result.get(index);
                if (index < 20) {
                    String field = index % 2 == 0 ? "secret" : "visible";
                    assertEquals("******", json.readTree(row.getRequestJson()).get(field).asText());
                    assertEquals("******", json.readTree(row.getResponseJson()).get("output").get(field).asText());
                } else if (request == 2) { assertNull(row.getRequestJson()); assertNull(row.getResponseJson()); }
                if (request == 2) assertNull(row.getCompiledHash());
            }
            for (String code : List.of("orders", "legacy")) {
                verify(access, times(request)).allowsByCode(Type.FLOW, code, "trace:internal:read");
                for (int version = 1; version <= 2; version++)
                    verify(jdbc, times(request)).query(org.mockito.ArgumentMatchers.anyString(), any(org.springframework.jdbc.core.RowMapper.class), eq(code), eq(version));
            }
        }
    }

    @Test
    void graphsAreBuiltOnlyFromVisibleEventPageAndRequireImplementationAccess() {
        var logs = mock(YcExecLogMapper.class);
        var steps = mock(YcExecStepMapper.class);
        var access = com.yicore.engine.security.ResourceAccessTestSupport.allowAll();
        var projection = mock(com.yicore.engine.trace.BusinessTraceProjection.class);
        var record = unfinished(41L, "trace-graphs", Instant.now());
        when(logs.selectOne(any())).thenReturn(record);
        var visible = new YcExecStep(); visible.setChainCode("visible-component"); visible.setChainVersion("3");
        when(steps.selectList(any())).thenReturn(List.of(visible));
        when(access.allowsImplementationStep("orders", "5")).thenReturn(true);
        var service = new YcTraceServiceImpl(logs, steps, mock(UnknownTraceReconciler.class), traceProperties(500), access);
        service.setBusinessTrace(projection);
        var detail = service.getByTraceId("trace-graphs");
        verify(access, times(2)).scopeStepImplementations(any());
        verify(projection).graphs(eq("orders"), eq("5"), same(detail.getSteps()));
        assertEquals("visible-component", detail.getSteps().getFirst().getChainCode());

        org.mockito.Mockito.clearInvocations(projection);
        when(access.allowsImplementationStep("orders", "5")).thenReturn(false);
        assertEquals(List.of(), service.getByTraceId("trace-graphs").getGraphs());
        verify(projection, org.mockito.Mockito.never()).graphs(any(), any(), any());
    }

    @org.junit.jupiter.api.BeforeEach void tenantIdentity() {
        var actor = new com.yicore.common.security.LoginUser(); actor.setUserId(1L); actor.setTenantId(1L); actor.setSuperAdmin(true);
        com.yicore.common.security.SecurityContext.set(actor);
    }
    @org.junit.jupiter.api.AfterEach void clearTenantIdentity() { com.yicore.common.security.SecurityContext.clear(); }

    @BeforeAll
    static void initializeStepMetadata() {
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                YcExecStep.class);
    }

    @Test
    void detailPagesStepsBySequenceAndReportsTotal() {
        YcExecLog record = new YcExecLog(); record.setTenantId(1L);
        record.setId(41L);
        record.setTraceId("trace-41");
        record.setChainName("orders");
        YcExecLogMapper logs = mock(YcExecLogMapper.class);
        YcExecStepMapper steps = mock(YcExecStepMapper.class);
        when(logs.selectOne(any())).thenReturn(record);
        when(steps.selectCount(any())).thenReturn(101L);
        List<YcExecStep> firstBatch = IntStream.rangeClosed(1, 101)
                .mapToObj(order -> {
                    YcExecStep step = new YcExecStep();
                    step.setStepOrder(order);
                    return step;
                }).toList();
        when(steps.selectList(any())).thenReturn(firstBatch, List.of(firstBatch.getLast()));
        YcTraceServiceImpl service = service(
                logs, steps, mock(UnknownTraceReconciler.class));

        YcTraceDetailVO first = service.getByTraceId("trace-41", null);
        YcTraceDetailVO second = service.getByTraceId("trace-41", 100);

        assertEquals(100, first.getSteps().size());
        assertEquals(100, first.getSteps().getLast().getStepOrder());
        assertEquals(101L, first.getStepTotal());
        assertEquals(true, first.isHasMore());
        assertEquals(List.of(101), second.getSteps().stream()
                .map(step -> step.getStepOrder()).toList());
        assertEquals(false, second.isHasMore());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<LambdaQueryWrapper<YcExecStep>> query =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(steps, org.mockito.Mockito.times(2)).selectList(query.capture());
        assertEquals(true, query.getAllValues().getFirst()
                .getSqlSegment().contains("LIMIT 101"));
        assertEquals(true, query.getAllValues().get(1)
                .getSqlSegment().contains("step_order"));
    }
    @ParameterizedTest
    @CsvSource({
            "0, 10, 1, 10",
            "-1, 10, 1, 10",
            "1, -1, 1, 1",
            "1, 0, 1, 1",
            "1, 101, 1, 100"
    })
    void listNormalizesMybatisPageBounds(
            int requestedCurrent,
            int requestedSize,
            long expectedCurrent,
            long expectedSize
    ) {
        YcTraceQueryDTO query = new YcTraceQueryDTO();
        query.setCurrent(requestedCurrent);
        query.setSize(requestedSize);
        YcExecLogMapper logs = mock(YcExecLogMapper.class);
        Page<YcExecLog> resultPage = new Page<>(expectedCurrent, expectedSize);
        resultPage.setRecords(List.of());
        when(logs.selectTracePage(any(Page.class), same(query), eq(500L), org.mockito.ArgumentMatchers.any()))
                .thenReturn(resultPage);
        YcTraceServiceImpl service = service(
                logs,
                mock(YcExecStepMapper.class),
                mock(UnknownTraceReconciler.class));

        service.list(query);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Page<YcExecLog>> pageCaptor = ArgumentCaptor.forClass(Page.class);
        verify(logs).selectTracePage(pageCaptor.capture(), same(query), eq(500L), org.mockito.ArgumentMatchers.any());
        assertEquals(expectedCurrent, pageCaptor.getValue().getCurrent());
        assertEquals(expectedSize, pageCaptor.getValue().getSize());
    }

    @Test
    void listDelegatesAttentionCategoryRiskSortAndConfiguredThreshold() {
        YcTraceQueryDTO query = new YcTraceQueryDTO();
        query.setAttentionType(TraceAttentionType.ATTENTION);
        query.setSortMode(TraceSortMode.RISK);
        YcExecLogMapper logs = mock(YcExecLogMapper.class);
        Page<YcExecLog> page = new Page<>(1, 10);
        page.setRecords(List.of());
        when(logs.selectTracePage(any(Page.class), same(query), eq(750L), org.mockito.ArgumentMatchers.any())).thenReturn(page);
        YcTraceServiceImpl service = new YcTraceServiceImpl(
                logs,
                mock(YcExecStepMapper.class),
                mock(UnknownTraceReconciler.class),
                traceProperties(750L), com.yicore.engine.security.ResourceAccessTestSupport.allowAll());

        service.list(query);

        verify(logs).selectTracePage(any(Page.class), same(query), eq(750L), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void listRejectsAmbiguousSuccessAndAttentionCategory() {
        YcTraceQueryDTO query = new YcTraceQueryDTO();
        query.setSuccess(0);
        query.setAttentionType(TraceAttentionType.FAILED);
        YcExecLogMapper logs = mock(YcExecLogMapper.class);
        YcTraceServiceImpl service = service(
                logs,
                mock(YcExecStepMapper.class),
                mock(UnknownTraceReconciler.class));

        EnginePlatformException failure = assertThrows(
                EnginePlatformException.class, () -> service.list(query));

        assertEquals(EngineErrorCode.INVALID_REQUEST, failure.code());
        verifyNoInteractions(logs);
    }

    @Test
    void listDefaultsEmptyQueryToTheLastHour() {
        YcTraceQueryDTO query = new YcTraceQueryDTO();
        YcExecLogMapper logs = mock(YcExecLogMapper.class);
        Page<YcExecLog> page = new Page<>(1, 10);
        page.setRecords(List.of());
        when(logs.selectTracePage(any(Page.class), same(query), eq(500L), org.mockito.ArgumentMatchers.any())).thenReturn(page);
        YcTraceServiceImpl service = service(
                logs, mock(YcExecStepMapper.class), mock(UnknownTraceReconciler.class));

        long before = System.currentTimeMillis();
        service.list(query);
        long after = System.currentTimeMillis();

        assertNotNull(query.getStartTimeFrom());
        assertNotNull(query.getStartTimeTo());
        assertEquals(3600_000L,
                query.getStartTimeTo().getTime() - query.getStartTimeFrom().getTime());
        assertEquals(true, query.getStartTimeTo().getTime() >= before);
        assertEquals(true, query.getStartTimeTo().getTime() <= after);
    }

    @Test
    void summaryDefaultsMissingStartRelativeToTheRequestedEnd() {
        YcTraceSummaryQueryDTO query = new YcTraceSummaryQueryDTO();
        query.setStartTimeTo(Date.from(Instant.parse("2026-09-25T01:00:00Z")));
        YcExecLogMapper logs = mock(YcExecLogMapper.class);
        YcTraceServiceImpl service = service(
                logs, mock(YcExecStepMapper.class), mock(UnknownTraceReconciler.class));

        service.summary(query);

        assertEquals(Instant.parse("2026-09-25T00:00:00Z"),
                query.getStartTimeFrom().toInstant());
        verify(logs).selectTraceSummary(same(query), eq(500L), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void listAndSummaryRejectWindowsLongerThanThirtyOneDays() {
        Date start = Date.from(Instant.parse("2026-08-01T00:00:00Z"));
        Date end = Date.from(Instant.parse("2026-09-02T00:00:00Z"));
        YcTraceQueryDTO listQuery = new YcTraceQueryDTO();
        listQuery.setStartTimeFrom(start);
        listQuery.setStartTimeTo(end);
        YcTraceSummaryQueryDTO summaryQuery = new YcTraceSummaryQueryDTO();
        summaryQuery.setStartTimeFrom(start);
        summaryQuery.setStartTimeTo(end);
        YcExecLogMapper logs = mock(YcExecLogMapper.class);
        YcTraceServiceImpl service = service(
                logs, mock(YcExecStepMapper.class), mock(UnknownTraceReconciler.class));

        assertEquals(EngineErrorCode.INVALID_REQUEST,
                assertThrows(EnginePlatformException.class, () -> service.list(listQuery)).code());
        assertEquals(EngineErrorCode.INVALID_REQUEST,
                assertThrows(EnginePlatformException.class, () -> service.summary(summaryQuery)).code());
        verifyNoInteractions(logs);
    }

    @Test
    void aSingleOldStartTimeCannotBypassTheWindowLimit() {
        YcTraceSummaryQueryDTO query = new YcTraceSummaryQueryDTO();
        query.setStartTimeFrom(Date.from(Instant.now().minus(Duration.ofDays(32))));
        YcExecLogMapper logs = mock(YcExecLogMapper.class);
        YcTraceServiceImpl service = service(
                logs, mock(YcExecStepMapper.class), mock(UnknownTraceReconciler.class));

        EnginePlatformException failure = assertThrows(
                EnginePlatformException.class, () -> service.summary(query));

        assertEquals(EngineErrorCode.INVALID_REQUEST, failure.code());
        verifyNoInteractions(logs);
    }

    @Test
    void reversedWindowIsRejectedBeforeTheMapperRuns() {
        YcTraceQueryDTO query = new YcTraceQueryDTO();
        query.setStartTimeFrom(Date.from(Instant.parse("2026-09-26T01:00:00Z")));
        query.setStartTimeTo(Date.from(Instant.parse("2026-09-26T00:00:00Z")));
        YcExecLogMapper logs = mock(YcExecLogMapper.class);
        YcTraceServiceImpl service = service(
                logs, mock(YcExecStepMapper.class), mock(UnknownTraceReconciler.class));

        EnginePlatformException failure = assertThrows(
                EnginePlatformException.class, () -> service.list(query));

        assertEquals(EngineErrorCode.INVALID_REQUEST, failure.code());
        verifyNoInteractions(logs);
    }

    @Test
    void exactTraceIdQueriesCanSearchOutsideTheDefaultWindow() {
        YcTraceQueryDTO listQuery = new YcTraceQueryDTO();
        listQuery.setTraceId("trace-41");
        Date start = Date.from(Instant.parse("2026-08-01T00:00:00Z"));
        Date end = Date.from(Instant.parse("2026-09-02T00:00:00Z"));
        listQuery.setStartTimeFrom(start);
        listQuery.setStartTimeTo(end);
        YcTraceSummaryQueryDTO summaryQuery = new YcTraceSummaryQueryDTO();
        summaryQuery.setTraceId("trace-41");
        summaryQuery.setStartTimeFrom(start);
        summaryQuery.setStartTimeTo(end);
        YcExecLogMapper logs = mock(YcExecLogMapper.class);
        Page<YcExecLog> page = new Page<>(1, 10);
        page.setRecords(List.of());
        when(logs.selectTracePage(any(Page.class), same(listQuery), eq(500L), org.mockito.ArgumentMatchers.any()))
                .thenReturn(page);
        YcTraceServiceImpl service = service(
                logs, mock(YcExecStepMapper.class), mock(UnknownTraceReconciler.class));

        service.list(listQuery);
        service.summary(summaryQuery);

        assertEquals(start, listQuery.getStartTimeFrom());
        assertEquals(end, listQuery.getStartTimeTo());
        assertEquals(start, summaryQuery.getStartTimeFrom());
        assertEquals(end, summaryQuery.getStartTimeTo());

        listQuery.setStartTimeFrom(null);
        listQuery.setStartTimeTo(null);
        summaryQuery.setStartTimeFrom(null);
        summaryQuery.setStartTimeTo(null);
        service.list(listQuery);
        service.summary(summaryQuery);

        assertNull(listQuery.getStartTimeFrom());
        assertNull(listQuery.getStartTimeTo());
        assertNull(summaryQuery.getStartTimeFrom());
        assertNull(summaryQuery.getStartTimeTo());
        verify(logs, times(2)).selectTraceSummary(same(summaryQuery), eq(500L), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void summaryPreservesOverlappingCountsAndConfiguredThreshold() {
        YcTraceSummaryQueryDTO query = new YcTraceSummaryQueryDTO();
        YcTraceSummaryAgg aggregate = new YcTraceSummaryAgg();
        aggregate.setTotalCount(10L);
        aggregate.setAttentionCount(4L);
        aggregate.setFailedCount(3L);
        aggregate.setSlowCount(2L);
        aggregate.setAbnormalCount(1L);
        YcExecLogMapper logs = mock(YcExecLogMapper.class);
        when(logs.selectTraceSummary(same(query), eq(750L), org.mockito.ArgumentMatchers.any())).thenReturn(aggregate);
        YcTraceServiceImpl service = new YcTraceServiceImpl(
                logs,
                mock(YcExecStepMapper.class),
                mock(UnknownTraceReconciler.class),
                traceProperties(750L), com.yicore.engine.security.ResourceAccessTestSupport.allowAll());

        YcTraceSummaryVO result = service.summary(query);

        assertEquals(10L, result.getTotalCount());
        assertEquals(4L, result.getAttentionCount());
        assertEquals(3L, result.getFailedCount());
        assertEquals(2L, result.getSlowCount());
        assertEquals(1L, result.getAbnormalCount());
        assertEquals(750L, result.getSlowThresholdMs());
    }

    @Test
    void summaryMapsNullAggregateValuesToZero() {
        YcTraceSummaryQueryDTO query = new YcTraceSummaryQueryDTO();
        YcExecLogMapper logs = mock(YcExecLogMapper.class);
        when(logs.selectTraceSummary(same(query), eq(500L), org.mockito.ArgumentMatchers.any()))
                .thenReturn(new YcTraceSummaryAgg());

        YcTraceSummaryVO result = service(
                logs,
                mock(YcExecStepMapper.class),
                mock(UnknownTraceReconciler.class)).summary(query);

        assertEquals(0L, result.getTotalCount());
        assertEquals(0L, result.getAttentionCount());
        assertEquals(0L, result.getFailedCount());
        assertEquals(0L, result.getSlowCount());
        assertEquals(0L, result.getAbnormalCount());
    }

    @Test
    void listAndDetailQueriesSurviveBestEffortUnknownCasFailure() {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        YcExecLog record = unfinished(30L, "trace-30", now.minusSeconds(66));
        YcExecLogMapper logs = mock(YcExecLogMapper.class);
        Page<YcExecLog> page = new Page<>(1, 10);
        page.setRecords(List.of(record));
        page.setTotal(1);
        when(logs.selectTracePage(any(Page.class), any(YcTraceQueryDTO.class), eq(500L), org.mockito.ArgumentMatchers.any()))
                .thenReturn(page);
        when(logs.selectOne(any())).thenReturn(record);
        when(logs.markUnknownIfUnfinished(30L))
                .thenThrow(new IllegalStateException("database unavailable"));
        YcExecStepMapper steps = mock(YcExecStepMapper.class);
        when(steps.selectList(any())).thenReturn(List.of());
        PublishedArtifactLoader artifacts = mock(PublishedArtifactLoader.class);
        when(artifacts.loadExactDocument("orders", "5")).thenReturn(document());
        UnknownTraceReconciler reconciler = new UnknownTraceReconciler(
                logs, artifacts, Clock.fixed(now, ZoneOffset.UTC), Duration.ofSeconds(5));
        YcTraceServiceImpl service = service(logs, steps, reconciler);

        PageResult<YcExecLogVO> list = assertDoesNotThrow(
                () -> service.list(new YcTraceQueryDTO()));
        YcTraceDetailVO detail = assertDoesNotThrow(
                () -> service.getByTraceId("trace-30"));

        assertEquals("RUNNING", list.getList().getFirst().getTraceStatus());
        assertEquals("RUNNING", detail.getTraceStatus());
    }

    @Test
    void listQuerySharesArtifactResolutionAcrossRecordsFromTheSameVersion() {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        YcExecLog first = unfinished(20L, "trace-20", now);
        YcExecLog second = unfinished(21L, "trace-21", now);
        YcExecLogMapper logs = mock(YcExecLogMapper.class);
        Page<YcExecLog> page = new Page<>(1, 10);
        page.setRecords(List.of(first, second));
        page.setTotal(2);
        when(logs.selectTracePage(any(Page.class), any(YcTraceQueryDTO.class), eq(500L), org.mockito.ArgumentMatchers.any()))
                .thenReturn(page);
        PublishedArtifactLoader artifacts = mock(PublishedArtifactLoader.class);
        when(artifacts.loadExactDocument("orders", "5")).thenReturn(document());
        UnknownTraceReconciler reconciler = new UnknownTraceReconciler(
                logs, artifacts, Clock.fixed(now, ZoneOffset.UTC), Duration.ofSeconds(5));
        YcTraceServiceImpl service = service(
                logs, mock(YcExecStepMapper.class), reconciler);

        PageResult<YcExecLogVO> result = service.list(new YcTraceQueryDTO());

        assertEquals(2, result.getList().size());
        verify(artifacts).loadExactDocument("orders", "5");
    }

    @Test
    void detailQueryReturnsExpiredUnfinishedTraceAsUnknownWithoutInventingOutcomeOrSteps()
            throws Exception {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        YcExecLog record = new YcExecLog(); record.setTenantId(1L);
        record.setId(11L);
        record.setTraceId("trace-11");
        record.setChainName("orders");
        record.setChainVersion("5");
        record.setTraceStatus("RUNNING");
        record.setStartTime(Date.from(now.minusSeconds(66)));
        YcExecLogMapper logs = mock(YcExecLogMapper.class);
        when(logs.selectOne(any())).thenReturn(record);
        when(logs.markUnknownIfUnfinished(11L)).thenReturn(1);
        YcExecStepMapper steps = mock(YcExecStepMapper.class);
        when(steps.selectList(any())).thenReturn(List.of());
        PublishedArtifactLoader artifacts = mock(PublishedArtifactLoader.class);
        when(artifacts.loadExactDocument("orders", "5")).thenReturn(document());
        UnknownTraceReconciler reconciler = new UnknownTraceReconciler(
                logs, artifacts, Clock.fixed(now, ZoneOffset.UTC), Duration.ofSeconds(5));
        YcTraceServiceImpl service = service(logs, steps, reconciler);

        YcTraceDetailVO detail = service.getByTraceId("trace-11");

        assertEquals("UNKNOWN", detail.getTraceStatus());
        assertNull(detail.getSuccess());
        assertNull(detail.getErrorMsg());
        assertEquals(List.of(), detail.getSteps());
    }

    @Test
    void listQueryAlsoReturnsExpiredUnfinishedTraceAsUnknown() {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        YcExecLog record = unfinished(12L, "trace-12", now.minusSeconds(66));
        YcExecLogMapper logs = mock(YcExecLogMapper.class);
        Page<YcExecLog> page = new Page<>(1, 10);
        page.setRecords(List.of(record));
        page.setTotal(1);
        when(logs.selectTracePage(any(Page.class), any(YcTraceQueryDTO.class), eq(500L), org.mockito.ArgumentMatchers.any()))
                .thenReturn(page);
        when(logs.markUnknownIfUnfinished(12L)).thenReturn(1);
        PublishedArtifactLoader artifacts = mock(PublishedArtifactLoader.class);
        when(artifacts.loadExactDocument("orders", "5")).thenReturn(document());
        UnknownTraceReconciler reconciler = new UnknownTraceReconciler(
                logs, artifacts, Clock.fixed(now, ZoneOffset.UTC), Duration.ofSeconds(5));
        YcTraceServiceImpl service = service(
                logs, mock(YcExecStepMapper.class), reconciler);

        PageResult<YcExecLogVO> result = service.list(new YcTraceQueryDTO());

        assertEquals("UNKNOWN", result.getList().getFirst().getTraceStatus());
        assertNull(result.getList().getFirst().getSuccess());
        assertNull(result.getList().getFirst().getErrorMsg());
    }

    private static YcExecLog unfinished(long id, String traceId, Instant startedAt) {
        YcExecLog record = new YcExecLog(); record.setTenantId(1L);
        record.setId(id);
        record.setTraceId(traceId);
        record.setChainName("orders");
        record.setChainVersion("5");
        record.setTraceStatus("RUNNING");
        record.setStartTime(Date.from(startedAt));
        return record;
    }

    private static YcTraceServiceImpl service(
            YcExecLogMapper logs,
            YcExecStepMapper steps,
            UnknownTraceReconciler reconciler) {
        return new YcTraceServiceImpl(logs, steps, reconciler, traceProperties(500L), com.yicore.engine.security.ResourceAccessTestSupport.allowAll());
    }

    private static TraceWorkspaceProperties traceProperties(long slowThresholdMs) {
        TraceWorkspaceProperties properties = new TraceWorkspaceProperties();
        properties.setSlowThresholdMs(slowThresholdMs);
        return properties;
    }

    private static IrDocument document() {
        return new IrDocument("1.1", null,
                new ExecutionLimits(60_000, 1_000, 16, 32, 10_000, 10 * 1024 * 1024),
                null);
    }
}
