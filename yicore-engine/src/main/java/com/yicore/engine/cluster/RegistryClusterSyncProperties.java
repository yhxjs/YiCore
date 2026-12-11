/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.cluster;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Data
@ConfigurationProperties(prefix = "yicore.registry.cluster-sync")
public class RegistryClusterSyncProperties {
    // 默认与 application.yml 对齐为 false：代码默认 true 会让"只设环境变量开 cluster-sync
    // 但未开 redis"的矛盾组合静默生效（进程内分发，跨实例同步失效）。
    private boolean enabled = false;
}
