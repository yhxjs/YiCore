/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.trace;

import jakarta.validation.constraints.Positive;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Data
@Validated
@ConfigurationProperties(prefix = "yicore.trace")
public class TraceWorkspaceProperties {

    @Positive
    private long slowThresholdMs = 5000L;

    /** 每 N 条轨迹事件一次 multi-row INSERT（摊薄同步写库往返）。 */
    @Positive
    private int writeBatchSize = TraceSession.DEFAULT_WRITE_BATCH_SIZE;

    /**
     * 全局并发轨迹写库许可数：超出时执行线程在预算内排队等待批写完成。
     * 调大前应结合 MySQL 写入能力评估（池容量见 hikari maximum-pool-size）。
     */
    @Positive
    private int maxConcurrentWrites = TraceSession.DEFAULT_MAX_CONCURRENT_WRITES;
}
