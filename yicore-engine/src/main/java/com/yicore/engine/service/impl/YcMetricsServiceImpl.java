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
import com.yicore.engine.domain.dto.YcDecisionRuleMetricAgg;
import com.yicore.engine.domain.vo.YcMetricsChainTopVO;
import com.yicore.engine.domain.vo.YcMetricsNodeTopVO;
import com.yicore.engine.domain.vo.YcMetricsOverviewVO;
import com.yicore.engine.domain.vo.YcMetricsTrendPointVO;
import com.yicore.engine.domain.vo.YcDecisionRuleMetricVO;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.mapper.YcExecLogMapper;
import com.yicore.engine.mapper.YcExecStepMapper;
import com.yicore.engine.retention.DataRetentionProperties;
import com.yicore.engine.service.YcMetricsService;
import com.yicore.engine.util.DurationPercentileUtil;
import com.yicore.engine.security.ResourceAccessService;
import com.yicore.engine.security.ResourceAccessService.Type;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class YcMetricsServiceImpl implements YcMetricsService {

    private static final int DEFAULT_TOP_N = 10;
    private static final int MAX_TOP_N = 50;
    private static final long MAX_WINDOW_MS = 31L * 24 * 3600_000L;
    private static final long THREE_DAYS_MS = 3L * 24 * 3600_000L;
    private static final DateTimeFormatter HOUR_BUCKET_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'");

    private final YcExecLogMapper ycExecLogMapper;
    private final YcExecStepMapper ycExecStepMapper;
    private final DataRetentionProperties dataRetentionProperties;
    private final ResourceAccessService resourceAccess;

    @Override
    public YcMetricsOverviewVO overview(YcMetricsQueryDTO query) {
        var scope = queryScope(query);
        validateWindow(query);
        Date start = query.getStartTime();
        Date end = query.getEndTime();
        String chainName = trim(query.getChainName());
        String mode = trim(query.getExecuteMode());

        YcMetricsOverviewAgg agg = ycExecLogMapper.selectOverviewAgg(start, end, chainName, mode, scope);
        YcMetricsOverviewVO vo = new YcMetricsOverviewVO();
        if (agg == null) {
            vo.setTotalCount(0L);
            vo.setSuccessCount(0L);
            vo.setFailCount(0L);
            vo.setRunningCount(0L);
            vo.setSampleSize(0L);
            return vo;
        }
        vo.setTotalCount(nz(agg.getTotalCount()));
        vo.setSuccessCount(nz(agg.getSuccessCount()));
        vo.setFailCount(nz(agg.getFailCount()));
        vo.setRunningCount(nz(agg.getRunningCount()));
        vo.setAvgDurationMs(agg.getAvgDurationMs());
        vo.setSuccessRate(rate(nz(agg.getSuccessCount()), nz(agg.getFailCount())));

        var percentiles = DurationPercentileUtil.summarize(
                ycExecLogMapper.selectDurationBuckets(start, end, chainName, mode, scope));
        vo.setSampleSize(percentiles.population());
        vo.setPercentileApproximate(percentiles.approximate());
        vo.setP50DurationMs(percentiles.p50());
        vo.setP95DurationMs(percentiles.p95());
        vo.setP99DurationMs(percentiles.p99());
        return vo;
    }

    @Override
    public List<YcMetricsTrendPointVO> trend(YcMetricsQueryDTO query) {
        var scope = queryScope(query);
        validateWindow(query);
        Date start = query.getStartTime();
        Date end = query.getEndTime();
        String chainName = trim(query.getChainName());
        String mode = trim(query.getExecuteMode());

        boolean dayBucket = resolveDayBucket(query, start, end);
        ChronoUnit bucketUnit = dayBucket ? ChronoUnit.DAYS : ChronoUnit.HOURS;
        Instant bucketOrigin = start.toInstant().truncatedTo(bucketUnit);
        long bucketSeconds = dayBucket ? 86400L : 3600L;

        List<YcMetricsTrendAgg> rows = ycExecLogMapper.selectTrendAgg(
                start, end, chainName, mode, Date.from(bucketOrigin), bucketSeconds, scope);
        Map<Long, YcMetricsTrendAgg> byKey = new HashMap<>();
        if (rows != null) {
            for (YcMetricsTrendAgg r : rows) {
                byKey.put(r.getBucketIndex(), r);
            }
        }

        long bucketCount = bucketUnit.between(bucketOrigin,
                end.toInstant().minusMillis(1).truncatedTo(bucketUnit)) + 1;
        List<YcMetricsTrendPointVO> result = new ArrayList<>((int) bucketCount);
        for (long index = 0; index < bucketCount; index++) {
            Instant bucketTime = bucketOrigin.plus(index, bucketUnit);
            String key = dayBucket ? LocalDate.ofInstant(bucketTime, ZoneOffset.UTC).toString() + " UTC"
                    : HOUR_BUCKET_FORMAT.format(LocalDateTime.ofInstant(bucketTime, ZoneOffset.UTC));
            YcMetricsTrendAgg agg = byKey.get(index);
            YcMetricsTrendPointVO p = new YcMetricsTrendPointVO();
            p.setBucketStart(key);
            if (agg != null) {
                p.setTotalCount(nz(agg.getTotalCount()));
                p.setSuccessCount(nz(agg.getSuccessCount()));
                p.setFailCount(nz(agg.getFailCount()));
                p.setAvgDurationMs(agg.getAvgDurationMs());
                p.setSuccessRate(rate(p.getSuccessCount(), p.getFailCount()));
            } else {
                p.setTotalCount(0L);
                p.setSuccessCount(0L);
                p.setFailCount(0L);
            }
            result.add(p);
        }
        return result;
    }

    @Override
    public List<YcMetricsChainTopVO> chainTop(YcMetricsQueryDTO query) {
        var scope = queryScope(query);
        validateWindow(query);
        Date start = query.getStartTime();
        Date end = query.getEndTime();
        String chainName = trim(query.getChainName());
        String mode = trim(query.getExecuteMode());
        int topN = clampTopN(query.getTopN());

        List<YcMetricsChainAgg> rows = ycExecLogMapper.selectChainAgg(start, end, chainName, mode, topN, scope);
        if (rows == null || rows.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> chainNames = rows.stream()
                .map(YcMetricsChainAgg::getChainName)
                .filter(StringUtils::isNotBlank)
                .distinct()
                .collect(Collectors.toList());

        Map<String, List<YcMetricsDurationBucket>> bucketsByChain = new HashMap<>();
        if (!chainNames.isEmpty()) {
            List<YcMetricsDurationBucket> buckets = ycExecLogMapper.selectChainDurationBuckets(
                    start, end, chainNames, chainName, mode, scope);
            if (buckets != null) {
                for (YcMetricsDurationBucket bucket : buckets) {
                    if (bucket.getGroupKey() != null) {
                        bucketsByChain.computeIfAbsent(bucket.getGroupKey(), k -> new ArrayList<>())
                                .add(bucket);
                    }
                }
            }
        }

        List<YcMetricsChainTopVO> result = new ArrayList<>(rows.size());
        for (YcMetricsChainAgg agg : rows) {
            YcMetricsChainTopVO vo = new YcMetricsChainTopVO();
            vo.setChainName(agg.getChainName());
            vo.setTotalCount(nz(agg.getTotalCount()));
            vo.setSuccessCount(nz(agg.getSuccessCount()));
            vo.setFailCount(nz(agg.getFailCount()));
            vo.setAvgDurationMs(agg.getAvgDurationMs());
            vo.setSuccessRate(rate(vo.getSuccessCount(), vo.getFailCount()));
            var percentiles = DurationPercentileUtil.summarize(
                    bucketsByChain.getOrDefault(agg.getChainName(), Collections.emptyList()));
            vo.setPercentileApproximate(percentiles.p95Approximate());
            vo.setP95DurationMs(percentiles.p95());
            result.add(vo);
        }
        return result;
    }

    @Override
    public List<YcMetricsNodeTopVO> nodeTop(YcMetricsQueryDTO query) {
        var scope = queryScope(query);
        validateWindow(query);
        Date start = query.getStartTime();
        Date end = query.getEndTime();
        String chainName = trim(query.getChainName());
        String mode = trim(query.getExecuteMode());
        int topN = clampTopN(query.getTopN());

        // 白名单映射：仅 failCount / avgDurationMs，禁止透传原始 orderBy
        String orderBy = "fail".equalsIgnoreCase(query.getOrderBySafe()) ? "failCount" : "avgDurationMs";
        var internalScope = resourceAccess.optionalQueryScope(Type.FLOW, "trace:internal:read");
        boolean archiveFirst = crossesStepRetentionBoundary(start, end);
        List<YcMetricsNodeAgg> rows = ycExecStepMapper.selectNodeAgg(
                start, end, chainName, mode, orderBy, topN, archiveFirst, scope, internalScope);
        if (rows == null || rows.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> nodeKeys = rows.stream()
                .map(YcMetricsNodeAgg::getNodeKey)
                .filter(StringUtils::isNotBlank)
                .distinct()
                .collect(Collectors.toList());

        Map<String, List<YcMetricsDurationBucket>> bucketsByKey = new HashMap<>();
        if (!nodeKeys.isEmpty()) {
            List<YcMetricsDurationBucket> buckets = ycExecStepMapper.selectNodeDurationBuckets(
                    start, end, nodeKeys, chainName, mode, archiveFirst, scope, internalScope);
            if (buckets != null) {
                for (YcMetricsDurationBucket bucket : buckets) {
                    if (bucket.getGroupKey() != null) {
                        bucketsByKey.computeIfAbsent(bucket.getGroupKey(), k -> new ArrayList<>())
                                .add(bucket);
                    }
                }
            }
        }

        List<YcMetricsNodeTopVO> result = new ArrayList<>(rows.size());
        for (YcMetricsNodeAgg agg : rows) {
            YcMetricsNodeTopVO vo = new YcMetricsNodeTopVO();
            vo.setChainCode(agg.getChainCode());
            vo.setNodeId(agg.getNodeId());
            vo.setNodeName(agg.getNodeName());
            vo.setNodeType(agg.getNodeType());
            vo.setTotalCount(nz(agg.getTotalCount()));
            vo.setFailCount(nz(agg.getFailCount()));
            vo.setAvgDurationMs(agg.getAvgDurationMs());
            // 失败率 = fail / total（与成功率 success/(success+fail) 分母语义不同）
            vo.setFailRate(ratio(vo.getFailCount(), vo.getTotalCount()));
            var percentiles = DurationPercentileUtil.summarize(
                    bucketsByKey.getOrDefault(agg.getNodeKey(), Collections.emptyList()));
            vo.setPercentileApproximate(percentiles.p95Approximate());
            vo.setP95DurationMs(percentiles.p95());
            result.add(vo);
        }
        return result;
    }

    @Override
    public List<YcDecisionRuleMetricVO> decisionRules(YcMetricsQueryDTO query) {
        var scope = queryScope(query);
        validateWindow(query);
        var internalScope = resourceAccess.optionalQueryScope(Type.COMPONENT, "component:implementation:read");
        List<YcDecisionRuleMetricAgg> rows = ycExecStepMapper.selectDecisionRuleMetrics(
                query.getStartTime(), query.getEndTime(), trim(query.getChainName()), trim(query.getExecuteMode()),
                clampTopN(query.getTopN()), scope, internalScope);
        if (rows == null || rows.isEmpty()) return Collections.emptyList();
        return rows.stream().map(row -> {
            long evaluations = nz(row.getEvaluationCount());
            long selected = nz(row.getSelectedCount());
            return new YcDecisionRuleMetricVO(row.getChainCode(), row.getChainVersion(), row.getNodeId(), row.getNodeName(),
                    row.getRuleId(), row.getResultCode(), row.getHitPolicy(), nz(row.getMatchedCount()), selected,
                    evaluations, ratio(selected, evaluations));
        }).toList();
    }

    private void validateWindow(YcMetricsQueryDTO query) {
        if (query == null || query.getStartTime() == null || query.getEndTime() == null) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST,
                    "startTime/endTime 不能为空");
        }
        if (!query.getEndTime().after(query.getStartTime())) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST,
                    "endTime 必须大于 startTime");
        }
        if (query.getEndTime().getTime() - query.getStartTime().getTime() > MAX_WINDOW_MS) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST,
                    "时间窗口不能超过 31 天，请缩小范围");
        }
        Instant oldestHotTime = Instant.now().minus(dataRetentionProperties.getAuditHotDays(), ChronoUnit.DAYS);
        if (query.getStartTime().toInstant().isBefore(oldestHotTime)) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST,
                    "指标查询起点超出执行摘要热层保留期");
        }
    }

    private ResourceAccessService.QueryScope queryScope(YcMetricsQueryDTO query) {
        String environment = query == null ? null : trim(query.getEnvironmentCode());
        if (StringUtils.isNotBlank(environment)
                && !List.of("development", "test", "production").contains(environment)) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST, "environmentCode 无效");
        }
        return resourceAccess.queryScope(Type.FLOW, "metrics:read").inEnvironment(environment);
    }

    private boolean resolveDayBucket(YcMetricsQueryDTO query, Date start, Date end) {
        if ("day".equalsIgnoreCase(query.getBucket())) {
            return true;
        }
        if ("hour".equalsIgnoreCase(query.getBucket())) {
            return false;
        }
        return end.getTime() - start.getTime() > THREE_DAYS_MS;
    }

    private int clampTopN(Integer topN) {
        if (topN == null || topN <= 0) {
            return DEFAULT_TOP_N;
        }
        return Math.min(topN, MAX_TOP_N);
    }

    private boolean crossesStepRetentionBoundary(Date start, Date end) {
        Instant cutoff = Instant.now().minus(
                dataRetentionProperties.getTroubleshootingHotDays(), ChronoUnit.DAYS);
        return start.toInstant().isBefore(cutoff) && end.toInstant().isAfter(cutoff);
    }

    /** 成功率：success / (success + fail)，分母 0 返回 null；保留 1 位小数 */
    private Double rate(long success, long fail) {
        long denom = success + fail;
        if (denom <= 0) {
            return null;
        }
        return Math.round(success * 1000.0 / denom) / 10.0;
    }

    /** 占比：num / denom，分母 0 返回 null；保留 1 位小数（用于失败率） */
    private Double ratio(long num, long denom) {
        if (denom <= 0) {
            return null;
        }
        return Math.round(num * 1000.0 / denom) / 10.0;
    }

    private long nz(Long v) {
        return v == null ? 0L : v;
    }

    private String trim(String s) {
        return StringUtils.isBlank(s) ? null : s.trim();
    }

}
