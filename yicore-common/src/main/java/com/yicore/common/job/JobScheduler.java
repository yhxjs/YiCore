/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.common.job;

/**
 * 可插拔调度 SPI：注册 / 更新 / 暂停 / 恢复 / 删除触发器。
 */
public interface JobScheduler {

    /**
     * 返回此调度器可处理的持久化 provider。
     *
     * @return 调度器 provider
     */
    JobProvider provider();

    /**
     * 注册新的任务触发器。
     *
     * @param spec 不可为空的触发规格
     * @return 同步结果
     */
    JobSyncResult schedule(JobTriggerSpec spec);

    /**
     * 使用最新规格更新已有任务。
     *
     * @param spec 不可为空的触发规格
     * @return 同步结果
     */
    JobSyncResult update(JobTriggerSpec spec);

    /**
     * 暂停指定任务且保留其调度配置。
     *
     * @param jobKey 不可为空的任务键
     */
    void pause(String jobKey);

    /**
     * 恢复指定任务的调度。
     *
     * @param jobKey 不可为空的任务键
     */
    void resume(String jobKey);

    /**
     * 删除指定任务及其调度状态。
     *
     * @param spec 包含持久化触发器身份的规格
     */
    void remove(JobTriggerSpec spec);
}
