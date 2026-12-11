/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute;

import com.yicore.engine.domain.vo.YcExecStepVO;
import com.yicore.engine.domain.vo.YcDebugResultVO;
import com.yicore.runtime.value.PlainJsonValues;

import java.util.List;
import java.util.Map;

/** Kernel-neutral result returned by the published-chain execution facade. */
public record YcExecuteResult(
        String traceId,
        Long execId,
        String status,
        Boolean success,
        Long durationMs,
        String message,
        Map<String, Object> output,
        List<YcExecStepVO> steps,
        String chainCode,
        String chainVersion,
        String compiledHash,
        String traceStatus,
        Long lastEventSequence
) {
    public YcExecuteResult {
        output = PlainJsonValues.mutableMapCopy(output);
        steps = steps == null ? List.of() : List.copyOf(steps);
    }

    public YcDebugResultVO toResponse() {
        YcDebugResultVO response = new YcDebugResultVO();
        response.setTraceId(this.traceId());
        response.setSuccess(this.success());
        response.setDurationMs(this.durationMs());
        response.setMessage(this.message());
        response.setData(this.output());
        response.setSteps(this.steps());
        response.setChainCode(this.chainCode());
        response.setChainVersion(this.chainVersion());
        response.setCompiledHash(this.compiledHash());
        response.setTraceStatus(this.traceStatus());
        response.setLastEventSequence(this.lastEventSequence());
        response.setExecutionStatus(this.status());
        return response;
    }

}
