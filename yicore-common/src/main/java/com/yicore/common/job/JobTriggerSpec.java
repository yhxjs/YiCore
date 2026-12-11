/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.common.job;

import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 定时触发规格：运营台配置后由 {@link JobScheduler} 落地到具体 provider。
 */
@Data
@NoArgsConstructor
public class JobTriggerSpec {

    /** 持久化触发器身份；改名、重启和外部调度回调均以此 ID 识别任务。 */
    private Long triggerId;

    private String jobKey;

    private String chainCode;

    private Long chainId;

    private String cron;

    /** 时区，如 Asia/Shanghai */
    private String zoneId;

    private String paramsJson;

    private boolean paused;

    /**
     * XXL JobInfo ID：schedule/update 入参可带（已有映射）；
     * xxl 实现成功后回写，供引擎更新 {@code yc_job_trigger.xxl_job_id}。
     */
    private Long xxlJobId;
}
