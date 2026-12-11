/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.service.impl;

import cn.hutool.core.bean.BeanUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.yicore.common.web.PageResult;
import com.yicore.common.web.PageQuery;
import com.yicore.engine.domain.dto.YcTraceQueryDTO;
import com.yicore.engine.domain.dto.YcTraceSummaryAgg;
import com.yicore.engine.domain.dto.YcTraceSummaryQueryDTO;
import com.yicore.engine.domain.po.YcExecLog;
import com.yicore.engine.domain.po.YcExecStep;
import com.yicore.engine.domain.vo.YcExecLogVO;
import com.yicore.engine.domain.vo.YcExecStepVO;
import com.yicore.engine.domain.vo.YcTraceDetailVO;
import com.yicore.engine.domain.vo.YcTraceSummaryVO;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.mapper.YcExecLogMapper;
import com.yicore.engine.mapper.YcExecStepMapper;
import com.yicore.engine.util.LikeKeywordEscapeUtil;
import com.yicore.engine.service.YcTraceService;
import com.yicore.engine.trace.UnknownTraceReconciler;
import com.yicore.engine.trace.TraceWorkspaceProperties;
import com.yicore.engine.security.ResourceAccessService;
import com.yicore.engine.security.ResourceAccessService.Type;
import com.yicore.engine.security.ResourceAccessService.FlowColumn;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class YcTraceServiceImpl implements YcTraceService {

    private static final int DETAIL_STEP_PAGE_SIZE = 100;
    private static final Duration DEFAULT_WINDOW = Duration.ofHours(1);
    private static final Duration MAX_WINDOW = Duration.ofDays(31);

    private final YcExecLogMapper ycExecLogMapper;
    private final YcExecStepMapper ycExecStepMapper;
    private final UnknownTraceReconciler unknownTraceReconciler;
    private final TraceWorkspaceProperties traceWorkspaceProperties;
    private final ResourceAccessService resourceAccess;
    private com.yicore.engine.trace.BusinessTraceProjection businessTrace;
    @org.springframework.beans.factory.annotation.Autowired
    public void setBusinessTrace(com.yicore.engine.trace.BusinessTraceProjection businessTrace) { this.businessTrace = businessTrace; }

    @Override
    public PageResult<YcExecLogVO> list(YcTraceQueryDTO queryDTO) {
        if (queryDTO.getSuccess() != null && queryDTO.getAttentionType() != null) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST,
                    "success 与 attentionType 不能同时使用");
        }
        TraceWindow window = boundedWindow(queryDTO.getTraceId(),
                queryDTO.getStartTimeFrom(), queryDTO.getStartTimeTo());
        queryDTO.setStartTimeFrom(window.start());
        queryDTO.setStartTimeTo(window.end());
        // mapper 内为 LIKE CONCAT 模糊匹配，先转义通配符防匹配面放大
        queryDTO.setChainName(LikeKeywordEscapeUtil.escape(queryDTO.getChainName()));
        queryDTO.setOperatorName(LikeKeywordEscapeUtil.escape(queryDTO.getOperatorName()));
        int current = PageQuery.normalizeCurrent(queryDTO.getCurrent());
        int size = PageQuery.normalizeSize(queryDTO.getSize());

        Page<YcExecLog> page = ycExecLogMapper.selectTracePage(
                new Page<>(current, size), queryDTO,
                traceWorkspaceProperties.getSlowThresholdMs(), resourceAccess.queryScope(Type.FLOW, "trace:read"));
        unknownTraceReconciler.reconcileBatch(page.getRecords());
        List<YcExecLogVO> voList = BeanUtil.copyToList(page.getRecords(), YcExecLogVO.class);
        var snapshots = new HashMap<TraceVersion, Optional<com.yicore.engine.trace.BusinessTraceProjection.Snapshot>>();
        var permissions = new HashMap<String, Boolean>();
        for (var result : voList) {
            boolean business = businessTrace != null && businessTrace.projectValues(result,
                    snapshots.computeIfAbsent(new TraceVersion(result.getChainName(), result.getChainVersion()),
                            key -> Optional.ofNullable(businessTrace.snapshot(key.code(), key.version()))).orElse(null));
            boolean internal = permissions.computeIfAbsent(result.getChainName(),
                    code -> resourceAccess.allowsByCode(Type.FLOW, code, "trace:internal:read"));
            projectPublicResult(result, business, internal);
        }
        return PageResult.of(voList, page.getTotal(), (int) page.getCurrent(), (int) page.getSize());
    }

    @Override
    public YcTraceSummaryVO summary(YcTraceSummaryQueryDTO queryDTO) {
        TraceWindow window = boundedWindow(queryDTO.getTraceId(),
                queryDTO.getStartTimeFrom(), queryDTO.getStartTimeTo());
        queryDTO.setStartTimeFrom(window.start());
        queryDTO.setStartTimeTo(window.end());
        // mapper 内为 LIKE CONCAT 模糊匹配，先转义通配符防匹配面放大
        queryDTO.setChainName(LikeKeywordEscapeUtil.escape(queryDTO.getChainName()));
        queryDTO.setOperatorName(LikeKeywordEscapeUtil.escape(queryDTO.getOperatorName()));
        YcTraceSummaryAgg aggregate = ycExecLogMapper.selectTraceSummary(
                queryDTO, traceWorkspaceProperties.getSlowThresholdMs(), resourceAccess.queryScope(Type.FLOW, "trace:read"));
        YcTraceSummaryVO summary = new YcTraceSummaryVO();
        summary.setTotalCount(aggregate == null ? 0L : zero(aggregate.getTotalCount()));
        summary.setAttentionCount(aggregate == null ? 0L : zero(aggregate.getAttentionCount()));
        summary.setFailedCount(aggregate == null ? 0L : zero(aggregate.getFailedCount()));
        summary.setSlowCount(aggregate == null ? 0L : zero(aggregate.getSlowCount()));
        summary.setAbnormalCount(aggregate == null ? 0L : zero(aggregate.getAbnormalCount()));
        summary.setSlowThresholdMs(traceWorkspaceProperties.getSlowThresholdMs());
        return summary;
    }

    @Override
    public YcTraceDetailVO getByTraceId(String traceId) {
        return getByTraceId(traceId, null);
    }

    @Override
    public YcTraceDetailVO getByTraceId(String traceId, Integer afterStepOrder) {
        if (StringUtils.isBlank(traceId)) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST,
                    "traceId 不能为空");
        }
        if (afterStepOrder != null && afterStepOrder < 0) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST,
                    "afterStepOrder 不能为负数");
        }
        YcExecLog execLog = ycExecLogMapper.selectOne(new LambdaQueryWrapper<YcExecLog>()
                .eq(YcExecLog::getTraceId, traceId)
                .orderByDesc(YcExecLog::getId)
                .last("LIMIT 1"));
        if (execLog == null) {
            throw new EnginePlatformException(EngineErrorCode.RESOURCE_NOT_FOUND,
                    "轨迹不存在: " + traceId);
        }
        com.yicore.common.security.TenantGuard.require(execLog.getTenantId());
        resourceAccess.requireByCode(Type.FLOW, execLog.getChainName(), "trace:read");
        unknownTraceReconciler.reconcile(execLog);
        YcTraceDetailVO detail = BeanUtil.copyProperties(execLog, YcTraceDetailVO.class);
        detail.setChainCode(execLog.getChainName());
        projectPublicResult(detail);
        // 异常栈可能包含深层私有实现；公开诊断只返回关联标识。
        detail.setErrorStack(null);
        boolean internal = resourceAccess.allowsByCode(Type.FLOW, execLog.getChainName(), "trace:internal:read");
        boolean business = businessTrace != null && businessTrace.snapshot(execLog.getChainName(), execLog.getChainVersion()) != null;
        if (!internal && !business) {
            detail.setSteps(Collections.emptyList());
            return detail;
        }
        LambdaQueryWrapper<YcExecStep> stepScope = new LambdaQueryWrapper<YcExecStep>()
                .eq(YcExecStep::getTraceId, traceId)
                .eq(YcExecStep::getExecId, execLog.getId());
        scopeSteps(stepScope, execLog, internal);
        Long stepTotal = ycExecStepMapper.selectCount(stepScope);
        detail.setStepTotal(stepTotal == null ? 0L : stepTotal);
        LambdaQueryWrapper<YcExecStep> pageScope = new LambdaQueryWrapper<YcExecStep>()
                .eq(YcExecStep::getTraceId, traceId)
                .eq(YcExecStep::getExecId, execLog.getId())
                .gt(afterStepOrder != null, YcExecStep::getStepOrder, afterStepOrder)
                .orderByAsc(YcExecStep::getStepOrder)
                .last("LIMIT " + (DETAIL_STEP_PAGE_SIZE + 1));
        scopeSteps(pageScope, execLog, internal);
        List<YcExecStep> steps = ycExecStepMapper.selectList(pageScope);
        if (steps == null || steps.isEmpty()) {
            detail.setSteps(Collections.emptyList());
        } else {
            detail.setHasMore(steps.size() > DETAIL_STEP_PAGE_SIZE);
            detail.setSteps(BeanUtil.copyToList(
                    steps.subList(0, Math.min(steps.size(), DETAIL_STEP_PAGE_SIZE)),
                    YcExecStepVO.class));
            if (businessTrace != null) businessTrace.steps(detail.getSteps(), internal);
        }
        if (businessTrace != null && internal && resourceAccess.allowsImplementationStep(execLog.getChainName(), execLog.getChainVersion())) {
            detail.setGraphs(businessTrace.graphs(execLog.getChainName(), execLog.getChainVersion(), detail.getSteps()));
        }
        return detail;
    }

    private void projectPublicResult(YcExecLogVO result) {
        boolean business = businessTrace != null && businessTrace.projectValues(result);
        projectPublicResult(result, business, resourceAccess.allowsByCode(Type.FLOW, result.getChainName(), "trace:internal:read"));
    }

    private record TraceVersion(String code, String version) { }

    private void projectPublicResult(YcExecLogVO result, boolean business, boolean internal) {
        if (!internal) {
            if (!business) { result.setRequestJson(null); result.setResponseJson(null); }
            result.setCompiledHash(null);
            result.setLastEventSequence(null);
        }
        // 原始失败文本可能携带内部脚本、SQL 或连接信息。
        if (result.getErrorMsg() != null) result.setErrorMsg("执行失败，请凭轨迹编号联系有权限的开发人员");
    }

    private void scopeSteps(LambdaQueryWrapper<YcExecStep> query, YcExecLog root, boolean internal) {
        if (internal) {
            resourceAccess.scopeFlowCode(query, FlowColumn.STEP, "trace:internal:read");
            resourceAccess.scopeStepImplementations(query);
        }
        else query.eq(YcExecStep::getChainCode, root.getChainName()).eq(YcExecStep::getChainVersion, root.getChainVersion())
                .in(YcExecStep::getEventType, List.of("NODE_STARTED", "NODE_SUCCEEDED", "NODE_FAILED", "DECISION_EVALUATED"));
    }

    private static long zero(Long value) {
        return value == null ? 0L : value;
    }

    private static TraceWindow boundedWindow(String traceId, Date start, Date end) {
        if (StringUtils.isNotBlank(traceId)) {
            return new TraceWindow(start, end);
        }
        Date boundedEnd = end == null ? new Date() : end;
        Date boundedStart = start == null
                ? Date.from(boundedEnd.toInstant().minus(DEFAULT_WINDOW)) : start;
        if (!boundedEnd.after(boundedStart)) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST,
                    "startTimeTo 必须大于 startTimeFrom");
        }
        if (Duration.between(boundedStart.toInstant(), boundedEnd.toInstant())
                .compareTo(MAX_WINDOW) > 0) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST,
                    "轨迹查询时间窗口不能超过 31 天，请缩小范围");
        }
        return new TraceWindow(boundedStart, boundedEnd);
    }

    private record TraceWindow(Date start, Date end) {
    }
}
