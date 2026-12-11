/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.common.job;

/**
 * 到期回调：进入引擎执行面（契约、轨迹、幂等等）。
 */
public interface JobHandler {

    /**
     * 执行一次已到期任务。
     *
     * @param spec 不可为空的触发规格
     */
    void execute(JobTriggerSpec spec);
}
