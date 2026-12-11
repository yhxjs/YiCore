/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.service;

import com.yicore.engine.domain.dto.YcDebugRequest;
import com.yicore.engine.domain.dto.YcExecuteOptions;
import com.yicore.engine.domain.vo.YcDebugResultVO;

/** 规则链执行入口（试跑与业务执行统一经此 Service）。 */
/**
 * 执行入口契约：debug（试跑）与 biz（业务执行）共享同一发布快照与预算约束。
 * 两类入口仅在 execute_mode 与失败语义（抛异常 vs returnFailureVo）上有差异。
 */
public interface YcExecuteService {

    /**
     * 试跑：execute_mode=debug，写 log+steps，返回 traceId 与 steps 摘要。
     */
    YcDebugResultVO debug(YcDebugRequest request);

    /**
     * 业务执行：execute_mode=biz（如定时触发），其余同 debug。
     * <p>失败时抛出异常，由调度调用方记录失败状态。
     */
    YcDebugResultVO execute(YcDebugRequest request);

    /**
     * 业务执行（可选项）：支持预生成 id、幂等/回调字段、returnFailureVo 等。
     * <p>当 options.returnFailureVo=true 时，链失败返回 success=false 的 VO 不抛异常；
     * 校验失败（链不存在/未启用/未装载/契约）仍抛平台异常。
     */
    YcDebugResultVO execute(YcDebugRequest request, YcExecuteOptions options);
}
