/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.yicore.engine.execute.ExecutionPhaseTracker;
import com.yicore.engine.execute.YcExecuteResult;
import com.yicore.runtime.budget.CancellationSource;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.function.Consumer;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class YcExecuteOptions {
    /** debug / biz / webhook */
    private String executeMode;
    private Long preassignedExecId;
    private String preassignedTraceId;
    private Boolean asyncFlag;
    private Boolean callbackRequested;
    private String idempotencyKey;
    /** Server-supplied execution identity and queue admission snapshot. */
    @JsonIgnore private String consumerCode;
    @JsonIgnore private Long executionTenantId;
    @JsonIgnore private Long executionUserId;
    @JsonIgnore private String pinnedVersion;
    @JsonIgnore private String pinnedHash;
    @JsonIgnore private String environmentCode;
    /**
     * execute 显式设为 true 时，链执行失败返回 success=false 的 VO；false/null 时传播失败异常。
     * debug 入口固定返回链执行失败 VO；入口参数校验及执行前失败仍可能抛出平台异常。
     */
    private Boolean returnFailureVo;
    /**
     * 调用方持有的“执行已启动、可取消”句柄：非空时 Facade 改用它作为运行时
     * CancellationSource（为空则 Facade 自建）。调用方（如异步 Worker）在租约
     * 丢失时 cancel 该句柄，运行时会在下一个节点边界以 RUNTIME_CANCELLED 停止。
     * 仅进程内传参，不参与序列化。
     */
    @JsonIgnore
    private transient CancellationSource cancellationSource;
    /** 每次执行独立的阶段确认；未知或已进入业务时必须保留幂等保护。仅进程内传参。 */
    @JsonIgnore
    private transient ExecutionPhaseTracker executionPhaseTracker;
    /** 完整结果持久化必须先于终态日志；失败时不得宣称可恢复。仅进程内传参。 */
    @JsonIgnore
    private transient Consumer<YcExecuteResult> resultCheckpoint;
}
