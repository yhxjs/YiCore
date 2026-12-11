/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.config;

import com.yicore.engine.execute.DbYcIdempotencyStore;
import com.yicore.engine.execute.CrossModeYcIdempotencyStore;
import com.yicore.engine.execute.RedissonYcIdempotencyStore;
import com.yicore.engine.execute.YcIdempotencyStore;
import com.yicore.engine.mapper.YcWebhookIdempotencyMapper;
import com.yicore.engine.mapper.YcExecutionJobMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.redisson.api.RedissonClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Selects the idempotency backend consistently with the optional Redis configuration. */
@Configuration(proxyBeanMethods = false)
public class IdempotencyStorageConfiguration {

    @Bean
    @ConditionalOnProperty(
            prefix = "yicore.redis",
            name = "enabled",
            havingValue = "false",
            matchIfMissing = true)
    public YcIdempotencyStore dbYcIdempotencyStore(YcWebhookIdempotencyMapper mapper,
            YcExecutionJobMapper jobs, PlatformTransactionManager transactions) {
        // Redis 关闭时仍需跨实例共享幂等状态，避免重复副作用。
        org.slf4j.LoggerFactory.getLogger(IdempotencyStorageConfiguration.class)
                .info("[IDEMPOTENCY-BACKEND] Using MySQL-backed idempotency store "
                        + "(multi-instance safe; enable yicore.redis.enabled=true to move this "
                        + "hot path onto Redis).");
        return new CrossModeYcIdempotencyStore(new DbYcIdempotencyStore(mapper), jobs, transactions);
    }

    @Bean
    @ConditionalOnProperty(prefix = "yicore.redis", name = "enabled", havingValue = "true")
    public YcIdempotencyStore redissonYcIdempotencyStore(RedissonClient client,
            YcExecutionJobMapper jobs, PlatformTransactionManager transactions) {
        return new CrossModeYcIdempotencyStore(new RedissonYcIdempotencyStore(client), jobs, transactions);
    }
}
