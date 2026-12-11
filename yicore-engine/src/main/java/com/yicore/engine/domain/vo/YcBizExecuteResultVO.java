/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain.vo;

import lombok.Data;

import java.util.List;
@Data
public class YcBizExecuteResultVO {

    public static final String ACCEPTED = "ACCEPTED";
    public static final String SUCCESS = "SUCCESS";
    public static final String FAILED = "FAILED";
    public static final String INDETERMINATE = "INDETERMINATE";
    public static final String CANCELLED = "CANCELLED";

    private String traceId;
    private String chainCode;
    private String chainVersion;
    private String compiledHash;
    private String traceStatus;
    private Long lastEventSequence;
    private String executionStatus;
    /** 字符串避免前端精度丢失 */
    private String execId;
    private String status;
    private Boolean success;
    private Long durationMs;
    private String message;
    private Object data;
    private List<YcExecStepVO> steps;
    private Boolean idempotentReplay;
    /**
     * 幂等保护因存储不可用被跳过时为 true（fail-open 模式）；
     * 调用方应感知幂等去重未生效，可能收到重复执行结果。
     */
    private Boolean idempotencyBypassed;
}
