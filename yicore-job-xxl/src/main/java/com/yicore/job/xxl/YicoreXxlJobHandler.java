/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.job.xxl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xxl.job.core.context.XxlJobHelper;
import com.xxl.job.core.handler.annotation.XxlJob;
import com.yicore.common.job.JobHandler;
import com.yicore.common.job.JobTriggerSpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.regex.Pattern;

/**
 * XXL 执行器回调：handler 名 {@code yicoreChainHandler}。
 * <p>
 * 解析 executorParam 严格版本信封，委托 classpath 上的
 * {@link JobHandler}（通常为 engine {@code ChainJobHandler}）。
 * 无 JobHandler Bean 时仅记录失败，避免模块循环依赖。
 */
@Component
public class YicoreXxlJobHandler {

    private static final Logger log = LoggerFactory.getLogger(YicoreXxlJobHandler.class);
    private static final Pattern RUNTIME_CODE = Pattern.compile(
            "^(YC-RUNTIME-(?:TIMEOUT|CANCELLED|LOOP-LIMIT|INPUT-LIMIT|NODE-LIMIT|CONTEXT-LIMIT"
                    + "|WRITE-CONFLICT|DEPTH-LIMIT|INTERNAL|CONDITION|LOOP|HALTED))(?=[:\\s]|$)");

    private final ObjectMapper objectMapper;
    private final JobHandler jobHandler;

    public YicoreXxlJobHandler(
            @Autowired(required = false) ObjectMapper objectMapper,
            @Autowired(required = false) JobHandler jobHandler) {
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
        this.jobHandler = jobHandler;
    }

    @XxlJob("yicoreChainHandler")
    public void yicoreChainHandler() {
        String param = XxlJobHelper.getJobParam();
        long jobId = XxlJobHelper.getJobId();
        XxlJobHelper.log("yicoreChainHandler jobId={}", jobId);
        try {
            if (jobHandler == null) {
                String msg = "无 JobHandler Bean，无法执行链（请确保 yicore-engine 在 classpath）";
                log.error(msg);
                XxlJobHelper.handleFail(msg);
                return;
            }
            JobTriggerSpec spec = parseSpec(param);
            jobHandler.execute(spec);
            XxlJobHelper.handleSuccess("ok jobId=" + jobId);
        } catch (Exception e) {
            String code = "YC-XXL-HANDLER-FAILED";
            if (e.getMessage() != null) {
                var matcher = RUNTIME_CODE.matcher(e.getMessage());
                if (matcher.find()) {
                    code = matcher.group(1);
                }
            }
            log.error("yicoreChainHandler 失败 jobId={} code={}", jobId, code);
            XxlJobHelper.log("yicoreChainHandler 失败 jobId={} code={}", jobId, code);
            XxlJobHelper.handleFail(code + " jobId=" + jobId);
        }
    }

    JobTriggerSpec parseSpec(String param) throws Exception {
        JobTriggerSpec spec = new JobTriggerSpec();
        if (param == null || param.isBlank() || !param.trim().startsWith("{")) {
            throw new IllegalArgumentException("XXL 执行参数必须为版本信封");
        }
        JsonNode root = objectMapper.readTree(param);
        JsonNode version = root.get("_yicoreExecutorParamVersion");
        JsonNode paramsJson = root.get("paramsJson");
        JsonNode metadata = root.get("trigger");
        if (version == null || !version.isIntegralNumber() || !version.canConvertToInt() || version.intValue() != 2
                || metadata == null || !metadata.isObject()
                || paramsJson == null || (!paramsJson.isNull() && !paramsJson.isTextual())) {
            throw new IllegalArgumentException("XXL 执行参数信封无效或版本不受支持");
        }
        JsonNode jobKey = metadata.get("jobKey");
        JsonNode triggerId = metadata.get("triggerId");
        JsonNode chainCode = metadata.get("chainCode");
        JsonNode chainId = metadata.get("chainId");
        JsonNode zoneId = metadata.get("zoneId");
        if (triggerId == null || !triggerId.isIntegralNumber() || !triggerId.canConvertToLong() || triggerId.longValue() <= 0
                || jobKey == null || !jobKey.isTextual() || jobKey.textValue().isBlank()
                || (chainCode != null && !chainCode.isTextual())
                || (chainId != null && (!chainId.isIntegralNumber() || !chainId.canConvertToLong()))
                || (zoneId != null && !zoneId.isTextual())) {
            throw new IllegalArgumentException("XXL 执行参数信封的调度元数据无效");
        }
        spec.setJobKey(jobKey.textValue());
        spec.setTriggerId(triggerId.longValue());
        spec.setParamsJson(paramsJson.isNull() ? null : paramsJson.textValue());
        if (metadata.hasNonNull("chainCode")) {
            spec.setChainCode(metadata.get("chainCode").asText());
        }
        if (metadata.has("chainId") && metadata.get("chainId").canConvertToLong()) {
            spec.setChainId(metadata.get("chainId").asLong());
        }
        if (metadata.hasNonNull("zoneId")) {
            spec.setZoneId(metadata.get("zoneId").asText());
        }
        return spec;
    }
}
