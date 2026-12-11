/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.service.impl;

import com.yicore.engine.domain.dto.YcDebugRequest;
import com.yicore.engine.domain.dto.YcExecuteOptions;
import com.yicore.engine.domain.vo.YcDebugResultVO;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.execute.YcExecuteResult;
import com.yicore.engine.execute.PublishedChainExecutionFacade;
import com.yicore.engine.service.YcExecuteService;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.Objects;

/** Existing API shell backed exclusively by the published Runtime facade. */
@Service
public final class YcExecuteServiceImpl implements YcExecuteService {
    private static final String MODE_DEBUG = "debug";
    private static final String MODE_BIZ = "biz";

    private final PublishedChainExecutionFacade facade;

    public YcExecuteServiceImpl(PublishedChainExecutionFacade facade) {
        this.facade = Objects.requireNonNull(facade, "facade");
    }

    @Override
    public YcDebugResultVO debug(YcDebugRequest request) {
        YcExecuteOptions options = options(MODE_DEBUG, null);
        options.setEnvironmentCode("development");
        if (request != null) {
            options.setPreassignedTraceId(request.getTraceId());
        }
        return execute(request, options, true);
    }

    @Override
    public YcDebugResultVO execute(YcDebugRequest request) {
        return execute(request, options(MODE_BIZ, null), false);
    }

    @Override
    public YcDebugResultVO execute(YcDebugRequest request, YcExecuteOptions options) {
        boolean returnFailure = options != null && Boolean.TRUE.equals(options.getReturnFailureVo());
        String mode = options == null
                ? MODE_BIZ : StringUtils.defaultIfBlank(options.getExecuteMode(), MODE_BIZ);
        return execute(request, options(mode, options), returnFailure);
    }

    private YcDebugResultVO execute(
            YcDebugRequest request, YcExecuteOptions options, boolean returnFailure) {
        if (request == null || StringUtils.isBlank(request.getChainName())) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST, "chainName 不能为空");
        }
        YcExecuteResult result = facade.execute(
                request.getChainName().trim(),
                request.getParams() == null ? Map.of() : request.getParams(),
                options);
        YcDebugResultVO response = result.toResponse();
        if (!Boolean.TRUE.equals(result.success()) && !returnFailure) {
            throw new EnginePlatformException(
                    EngineErrorCode.VALIDATION_FAILED,
                    StringUtils.defaultIfBlank(result.message(), "执行失败"));
        }
        return response;
    }

    private static YcExecuteOptions options(String mode, YcExecuteOptions source) {
        return YcExecuteOptions.builder()
                .executeMode(mode)
                .preassignedExecId(source == null ? null : source.getPreassignedExecId())
                .preassignedTraceId(source == null ? null : source.getPreassignedTraceId())
                .asyncFlag(source == null ? null : source.getAsyncFlag())
                .callbackRequested(source == null ? null : source.getCallbackRequested())
                .idempotencyKey(source == null ? null : source.getIdempotencyKey())
                .consumerCode(source == null ? null : source.getConsumerCode())
                .executionTenantId(source == null ? null : source.getExecutionTenantId())
                .executionUserId(source == null ? null : source.getExecutionUserId())
                .pinnedVersion(source == null ? null : source.getPinnedVersion())
                .pinnedHash(source == null ? null : source.getPinnedHash())
                .environmentCode(source == null ? null : source.getEnvironmentCode())
                .returnFailureVo(source == null ? null : source.getReturnFailureVo())
                .cancellationSource(source == null ? null : source.getCancellationSource())
                .executionPhaseTracker(source == null ? null : source.getExecutionPhaseTracker())
                .resultCheckpoint(source == null ? null : source.getResultCheckpoint())
                .build();
    }
}
