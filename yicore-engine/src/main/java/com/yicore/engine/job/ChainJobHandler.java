/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.job;

import com.yicore.common.job.JobHandler;
import com.yicore.common.job.JobTriggerSpec;
import com.yicore.engine.domain.dto.YcDebugRequest;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.service.YcExecuteService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.core.type.TypeReference;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 将 {@link JobTriggerSpec} 转为链执行并复用统一执行入口。
 */
@Component
@RequiredArgsConstructor
public class ChainJobHandler implements JobHandler {

    private static final Logger log = LoggerFactory.getLogger(ChainJobHandler.class);

    private final YcExecuteService ycExecuteService;
    private final com.yicore.engine.security.ExecutionAdmission admission;
    private final ObjectMapper objectMapper;
    @Override
    public void execute(JobTriggerSpec spec) {
        if (spec == null) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST, "任务配置不能为空");
        }
        var saved = admission.scheduled(spec);
        String chainName = saved.getChainCode();
        if (StringUtils.isBlank(chainName)) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST,
                    "任务缺少有效链目标: jobKey=" + spec.getJobKey());
        }
        YcDebugRequest req = new YcDebugRequest();
        req.setChainName(chainName.trim());
        String paramsJson = StringUtils.defaultIfBlank(saved.getParamsJson(), "{}");
        try {
            JsonNode paramsNode = objectMapper.readTree(paramsJson);
            if (paramsNode == null || !paramsNode.isObject()) {
                throw invalidParams(spec, null);
            }
            Map<String, Object> params = objectMapper.convertValue(
                    paramsNode, new TypeReference<>() { });
            req.setParams(params);
        } catch (EnginePlatformException failure) {
            throw failure;
        } catch (Exception malformed) {
            throw invalidParams(spec, malformed);
        }
        ycExecuteService.execute(req, com.yicore.engine.domain.dto.YcExecuteOptions.builder()
                .executeMode("job").executionUserId(saved.getExecutionUserId())
                .environmentCode(saved.getEnvironmentCode()).build());
        log.info("ChainJobHandler 触发链完成: jobKey={} chain={}", spec.getJobKey(), chainName);
    }



    private static EnginePlatformException invalidParams(
            JobTriggerSpec spec, Throwable cause) {
        return new EnginePlatformException(
                EngineErrorCode.VALIDATION_FAILED,
                "任务参数配置非法: jobKey=" + spec.getJobKey(),
                cause);
    }
}
