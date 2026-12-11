/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.common.job;

/**
 * 空调度：provider=none 时禁用定时，全部方法 no-op。
 */
public class NoOpJobScheduler implements JobScheduler {

    @Override
    public JobProvider provider() {
        return JobProvider.NONE;
    }

    @Override
    public JobSyncResult schedule(JobTriggerSpec spec) {
        return JobSyncResult.none();
    }

    @Override
    public JobSyncResult update(JobTriggerSpec spec) {
        return JobSyncResult.none();
    }

    @Override
    public void pause(String jobKey) {
    }

    @Override
    public void resume(String jobKey) {
    }

    @Override
    public void remove(JobTriggerSpec spec) {
    }
}
