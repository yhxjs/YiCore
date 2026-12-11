/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.service.impl;

import com.yicore.engine.domain.dto.YcMetricsChainAgg;
import com.yicore.engine.domain.dto.YcMetricsDurationBucket;
import com.yicore.engine.domain.dto.YcMetricsNodeAgg;
import com.yicore.engine.domain.dto.YcMetricsOverviewAgg;
import com.yicore.engine.domain.dto.YcMetricsQueryDTO;
import com.yicore.engine.domain.dto.YcMetricsTrendAgg;
import com.yicore.engine.domain.vo.YcMetricsChainTopVO;
import com.yicore.engine.domain.vo.YcMetricsNodeTopVO;
import com.yicore.engine.mapper.YcExecLogMapper;
import com.yicore.engine.mapper.YcExecStepMapper;
import com.yicore.engine.retention.DataRetentionProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.TimeZone;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class YcMetricsServiceImplTest {

    @Mock
    private YcExecLogMapper ycExecLogMapper;
    @Mock
    private YcExecStepMapper ycExecStepMapper;
    @Spy
    private DataRetentionProperties dataRetentionProperties = new DataRetentionProperties();

    @Mock
    private com.yicore.engine.security.ResourceAccessService resourceAccess;

    @InjectMocks
    private YcMetricsServiceImpl service;

    @BeforeEach
    void stubAccessScope() {
        org.mockito.Mockito.lenient().when(resourceAccess.queryScope(
                com.yicore.engine.security.ResourceAccessService.Type.FLOW, "metrics:read"))
                .thenReturn(new com.yicore.engine.security.ResourceAccessService.QueryScope(null, true,
                        "FLOW", "metrics:read", 1L, false));
    }

    private YcMetricsQueryDTO query24h() {
        YcMetricsQueryDTO q = new YcMetricsQueryDTO();
        long now = System.currentTimeMillis();
        q.setStartTime(new Date(now - 24L * 3600_000));
        q.setEndTime(new Date(now));
        return q;
    }

    @Test
    void overview_successRate_excludesRunning() {
        YcMetricsOverviewAgg agg = new YcMetricsOverviewAgg();
        agg.setTotalCount(10L);
        agg.setSuccessCount(7L);
        agg.setFailCount(2L);
        agg.setRunningCount(1L);
        agg.setAvgDurationMs(123.0);
        when(ycExecLogMapper.selectOverviewAgg(any(), any(), any(), any(), org.mockito.ArgumentMatchers.any())).thenReturn(agg);
        when(ycExecLogMapper.selectDurationBuckets(any(), any(), any(), any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(List.of(bucket(null, 10, 1), bucket(null, 20, 1),
                        bucket(null, 30, 1), bucket(null, 40, 1), bucket(null, 50, 1)));

        var vo = service.overview(query24h());

        assertEquals(10L, vo.getTotalCount());
        assertEquals(1L, vo.getRunningCount());
        // 7 / (7+2) = 77.8
        assertEquals(77.8, vo.getSuccessRate(), 0.1);
        assertEquals(5L, vo.getSampleSize());
        // 样本 [10,20,30,40,50] p50=30 p95=50 p99=50
        assertEquals(30L, vo.getP50DurationMs());
        assertEquals(50L, vo.getP95DurationMs());
        assertEquals(50L, vo.getP99DurationMs());
        assertFalse(Boolean.TRUE.equals(vo.getPercentileApproximate()));
        verify(ycExecLogMapper).selectDurationBuckets(any(), any(), any(), any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void metricsQueriesCarryValidatedEnvironmentIntoAuthorizationScope() {
        var query = query24h();
        query.setEnvironmentCode("test");
        when(ycExecLogMapper.selectOverviewAgg(any(), any(), any(), any(), any())).thenReturn(new YcMetricsOverviewAgg());
        when(ycExecLogMapper.selectDurationBuckets(any(), any(), any(), any(), any())).thenReturn(Collections.emptyList());

        service.overview(query);

        var scope = org.mockito.ArgumentCaptor.forClass(com.yicore.engine.security.ResourceAccessService.QueryScope.class);
        verify(ycExecLogMapper).selectOverviewAgg(any(), any(), any(), any(), scope.capture());
        assertEquals("test", scope.getValue().environmentCode());
    }

    @Test
    void metricsRejectUnknownEnvironmentBeforeQuerying() {
        var query = query24h();
        query.setEnvironmentCode("staging");

        assertThrows(com.yicore.engine.exception.EnginePlatformException.class, () -> service.overview(query));
        org.mockito.Mockito.verifyNoInteractions(ycExecLogMapper);
    }

    @Test
    void overview_zeroDenominator_rateNull() {
        YcMetricsOverviewAgg agg = new YcMetricsOverviewAgg();
        agg.setTotalCount(1L);
        agg.setSuccessCount(0L);
        agg.setFailCount(0L);
        agg.setRunningCount(1L);
        when(ycExecLogMapper.selectOverviewAgg(any(), any(), any(), any(), org.mockito.ArgumentMatchers.any())).thenReturn(agg);
        when(ycExecLogMapper.selectDurationBuckets(any(), any(), any(), any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(Collections.emptyList());

        var vo = service.overview(query24h());

        assertNull(vo.getSuccessRate());
        assertNull(vo.getAvgDurationMs());
        assertNull(vo.getP50DurationMs());
        assertEquals(0L, vo.getSampleSize());
    }

    @Test
    void overview_geometricBucket_marksApproximate() {
        YcMetricsOverviewAgg agg = new YcMetricsOverviewAgg();
        agg.setTotalCount(20000L);
        agg.setSuccessCount(10000L);
        agg.setFailCount(10000L);
        agg.setRunningCount(0L);
        when(ycExecLogMapper.selectOverviewAgg(any(), any(), any(), any(), org.mockito.ArgumentMatchers.any())).thenReturn(agg);
        when(ycExecLogMapper.selectDurationBuckets(any(), any(), any(), any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(List.of(bucket(null, 1001, 20000)));

        var vo = service.overview(query24h());

        assertTrue(Boolean.TRUE.equals(vo.getPercentileApproximate()));
        assertEquals(20000L, vo.getSampleSize());
        verify(ycExecLogMapper).selectDurationBuckets(any(), any(), any(), any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void trend_serverFillsEmptyBuckets() {
        // 仅返回一个桶；service 必须补齐窗口内其余桶为 0
        YcMetricsTrendAgg b = new YcMetricsTrendAgg();
        b.setBucketIndex(1L);
        b.setTotalCount(5L);
        b.setSuccessCount(4L);
        b.setFailCount(1L);
        b.setAvgDurationMs(100.0);
        when(ycExecLogMapper.selectTrendAgg(any(), any(), any(), any(), any(), anyLong(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(Collections.singletonList(b));

        var points = service.trend(query24h());

        // 24 小时窗口 + hour 桶，应至少补齐到一个完整序列（含返回的那一桶）
        assertTrue(points.size() >= 2);
        // 至少存在一个全 0 空桶
        boolean hasEmptyBucket = points.stream()
                .anyMatch(p -> p.getTotalCount() != null && p.getTotalCount() == 0L);
        assertTrue(hasEmptyBucket);
        // 返回的那一桶值正确
        var returned = points.stream().filter(p -> p.getTotalCount() == 5L).findFirst();
        assertTrue(returned.isPresent());
        assertEquals(80.0, returned.get().getSuccessRate(), 0.01);
    }

    @Test
    void trendBucketsUseUtcRegardlessOfJvmDefault() {
        TimeZone previous = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
        try {
            YcMetricsQueryDTO query = new YcMetricsQueryDTO();
            query.setStartTime(Date.from(java.time.Instant.parse("2026-09-25T00:30:00Z")));
            query.setEndTime(Date.from(java.time.Instant.parse("2026-09-25T01:30:00Z")));
            query.setBucket("hour");
            YcMetricsTrendAgg bucket = new YcMetricsTrendAgg();
            bucket.setBucketIndex(0L);
            bucket.setTotalCount(5L);
            when(ycExecLogMapper.selectTrendAgg(any(), any(), any(), any(), any(), anyLong(), org.mockito.ArgumentMatchers.any()))
                    .thenReturn(List.of(bucket));

            var points = service.trend(query);

            assertEquals(List.of("2026-09-25 00:00 UTC", "2026-09-25 01:00 UTC"),
                    points.stream().map(p -> p.getBucketStart()).toList());
            assertEquals(5L, points.get(0).getTotalCount());
        } finally {
            TimeZone.setDefault(previous);
        }
    }

    @Test
    void chainTop_p95FromSamples() {
        YcMetricsChainAgg agg = new YcMetricsChainAgg();
        agg.setChainName("orderChain");
        agg.setTotalCount(10L);
        agg.setSuccessCount(8L);
        agg.setFailCount(2L);
        agg.setAvgDurationMs(50.0);
        when(ycExecLogMapper.selectChainAgg(any(), any(), any(), any(), any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(Collections.singletonList(agg));
        when(ycExecLogMapper.selectChainDurationBuckets(any(), any(), any(), any(), any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(List.of(bucket("orderChain", 10, 1), bucket("orderChain", 90, 1)));

        List<YcMetricsChainTopVO> list = service.chainTop(query24h());

        assertEquals(1, list.size());
        YcMetricsChainTopVO vo = list.get(0);
        assertEquals("orderChain", vo.getChainName());
        // 聚合行 totalCount
        assertEquals(10L, vo.getTotalCount());
        assertEquals(80.0, vo.getSuccessRate(), 0.01);
        // 样本 [10,90] p95=90
        assertEquals(90L, vo.getP95DurationMs());
        assertFalse(Boolean.TRUE.equals(vo.getPercentileApproximate()));
    }

    @Test
    void chainTop_passesExecuteModeToSampleQuery() {
        YcMetricsQueryDTO q = query24h();
        q.setExecuteMode("debug");
        q.setChainName("orderChain");

        YcMetricsChainAgg agg = new YcMetricsChainAgg();
        agg.setChainName("orderChain");
        agg.setTotalCount(3L);
        agg.setSuccessCount(3L);
        agg.setFailCount(0L);
        when(ycExecLogMapper.selectChainAgg(any(), any(), eq("orderChain"), eq("debug"), any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(Collections.singletonList(agg));
        when(ycExecLogMapper.selectChainDurationBuckets(any(), any(), any(), any(), any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(Collections.emptyList());

        service.chainTop(q);

        verify(ycExecLogMapper).selectChainDurationBuckets(
                any(), any(), anyList(), eq("orderChain"), eq("debug"), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void chainTop_requestsBucketsForMultipleChains() {
        YcMetricsChainAgg first = new YcMetricsChainAgg();
        first.setChainName("firstChain");
        YcMetricsChainAgg second = new YcMetricsChainAgg();
        second.setChainName("secondChain");
        when(ycExecLogMapper.selectChainAgg(any(), any(), any(), any(), any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(Arrays.asList(first, second));
        when(ycExecLogMapper.selectChainDurationBuckets(any(), any(), any(), any(), any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(Collections.emptyList());

        service.chainTop(query24h());

        verify(ycExecLogMapper).selectChainDurationBuckets(
                any(), any(), anyList(), any(), any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void nodeTop_ordersByFailByDefault() {
        YcMetricsNodeAgg agg = new YcMetricsNodeAgg();
        agg.setNodeKey("httpNode");
        agg.setChainCode("order-chain");
        agg.setNodeId("httpNode");
        agg.setNodeName("HTTP请求");
        agg.setNodeType("common");
        agg.setTotalCount(6L);
        agg.setFailCount(3L);
        agg.setAvgDurationMs(200.0);
        when(ycExecStepMapper.selectNodeAgg(any(), any(), any(), any(), eq("failCount"), any(), anyBoolean(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(Collections.singletonList(agg));
        when(ycExecStepMapper.selectNodeDurationBuckets(any(), any(), any(), any(), any(), anyBoolean(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(Collections.emptyList());

        List<YcMetricsNodeTopVO> list = service.nodeTop(query24h());

        assertEquals(1, list.size());
        YcMetricsNodeTopVO vo = list.get(0);
        assertEquals("httpNode", vo.getNodeId());
        assertEquals("order-chain", vo.getChainCode());
        assertEquals(3L, vo.getFailCount());
        // 3/6 = 50
        assertEquals(50.0, vo.getFailRate(), 0.01);
        assertNull(vo.getP95DurationMs());
        assertFalse(Boolean.TRUE.equals(vo.getPercentileApproximate()));
    }

    @Test
    void topP95MarksGeometricBucketsAsApproximate() {
        YcMetricsChainAgg chain = new YcMetricsChainAgg();
        chain.setChainName("large-chain");
        when(ycExecLogMapper.selectChainAgg(any(), any(), any(), any(), any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(List.of(chain));
        when(ycExecLogMapper.selectChainDurationBuckets(any(), any(), any(), any(), any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(List.of(bucket("large-chain", 1001, 5000)));

        YcMetricsNodeAgg node = new YcMetricsNodeAgg();
        node.setNodeKey("large-node");
        when(ycExecStepMapper.selectNodeAgg(any(), any(), any(), any(), any(), any(), anyBoolean(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(List.of(node));
        when(ycExecStepMapper.selectNodeDurationBuckets(any(), any(), any(), any(), any(), anyBoolean(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(List.of(bucket("large-node", 1001, 5000)));

        assertTrue(Boolean.TRUE.equals(service.chainTop(query24h()).get(0).getPercentileApproximate()));
        assertTrue(Boolean.TRUE.equals(service.nodeTop(query24h()).get(0).getPercentileApproximate()));
    }

    @Test
    void nodeTop_passesExecuteModeToSampleQuery() {
        YcMetricsQueryDTO q = query24h();
        q.setExecuteMode("debug");
        q.setChainName("orderChain");

        YcMetricsNodeAgg agg = new YcMetricsNodeAgg();
        agg.setNodeKey("httpNode");
        agg.setNodeName("HTTP");
        agg.setTotalCount(2L);
        agg.setFailCount(1L);
        when(ycExecStepMapper.selectNodeAgg(any(), any(), eq("orderChain"), eq("debug"), any(), any(), anyBoolean(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(Collections.singletonList(agg));
        when(ycExecStepMapper.selectNodeDurationBuckets(any(), any(), any(), any(), any(), anyBoolean(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(Collections.emptyList());

        service.nodeTop(q);

        verify(ycExecStepMapper).selectNodeDurationBuckets(
                any(), any(), anyList(), eq("orderChain"), eq("debug"), anyBoolean(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void nodeTop_requestsBucketsForMultipleNodes() {
        YcMetricsNodeAgg first = new YcMetricsNodeAgg();
        first.setNodeKey("firstNode");
        YcMetricsNodeAgg second = new YcMetricsNodeAgg();
        second.setNodeKey("secondNode");
        when(ycExecStepMapper.selectNodeAgg(any(), any(), any(), any(), any(), any(), anyBoolean(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(Arrays.asList(first, second));
        when(ycExecStepMapper.selectNodeDurationBuckets(any(), any(), any(), any(), any(), anyBoolean(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(Collections.emptyList());

        service.nodeTop(query24h());

        verify(ycExecStepMapper).selectNodeDurationBuckets(
                any(), any(), anyList(), any(), any(), anyBoolean(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void nodeTopScansArchiveFirstOnlyWhenWindowCrossesStepRetentionBoundary() {
        long now = System.currentTimeMillis();
        Date crossingStart = new Date(now - 30L * 24 * 3600_000);
        Date crossingEnd = new Date(now);
        YcMetricsQueryDTO crossing = new YcMetricsQueryDTO();
        crossing.setStartTime(crossingStart);
        crossing.setEndTime(crossingEnd);

        Date historicalStart = new Date(now - 60L * 24 * 3600_000);
        Date historicalEnd = new Date(now - 59L * 24 * 3600_000);
        YcMetricsQueryDTO historical = new YcMetricsQueryDTO();
        historical.setStartTime(historicalStart);
        historical.setEndTime(historicalEnd);

        service.nodeTop(crossing);
        service.nodeTop(historical);

        verify(ycExecStepMapper).selectNodeAgg(eq(crossingStart), eq(crossingEnd),
                isNull(), isNull(), eq("failCount"), eq(10), eq(true), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        verify(ycExecStepMapper).selectNodeAgg(eq(historicalStart), eq(historicalEnd),
                isNull(), isNull(), eq("failCount"), eq(10), eq(false), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void windowExceeds31Days_throws() {
        YcMetricsQueryDTO q = new YcMetricsQueryDTO();
        long now = System.currentTimeMillis();
        q.setStartTime(new Date(now - 32L * 24 * 3600_000));
        q.setEndTime(new Date(now));
        assertThrows(com.yicore.engine.exception.EnginePlatformException.class,
                () -> service.overview(q));
    }

    @Test
    void archivedHistoricalWindowIsRejectedInsteadOfReturningAnIncompleteCount() {
        YcMetricsQueryDTO query = new YcMetricsQueryDTO();
        long now = System.currentTimeMillis();
        query.setStartTime(new Date(now - 91L * 24 * 3600_000));
        query.setEndTime(new Date(now - 90L * 24 * 3600_000));

        assertThrows(com.yicore.engine.exception.EnginePlatformException.class,
                () -> service.overview(query));
    }

    private static YcMetricsDurationBucket bucket(String groupKey, long index, long count) {
        YcMetricsDurationBucket bucket = new YcMetricsDurationBucket();
        bucket.setGroupKey(groupKey);
        bucket.setDurationBucket(index);
        bucket.setBucketCount(count);
        return bucket;
    }

}
