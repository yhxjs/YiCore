/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.config;

import com.yicore.engine.execute.CrossModeYcIdempotencyStore;
import com.yicore.engine.execute.YcIdempotencyStore;
import com.yicore.engine.mapper.YcWebhookIdempotencyMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.redisson.api.RedissonClient;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.junit.jupiter.api.Assertions.assertThrows;

class IdempotencyStorageConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(IdempotencyStorageConfiguration.class)
            .withBean(YcWebhookIdempotencyMapper.class,
                    () -> org.mockito.Mockito.mock(YcWebhookIdempotencyMapper.class))
            .withBean(com.yicore.engine.mapper.YcExecutionJobMapper.class,
                    () -> mock(com.yicore.engine.mapper.YcExecutionJobMapper.class))
            .withBean(org.springframework.transaction.PlatformTransactionManager.class,
                    () -> mock(org.springframework.transaction.PlatformTransactionManager.class));

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void synchronousReservationCannotReuseAnAsynchronousKey(boolean redisEnabled) {
        contextRunner.withPropertyValues("yicore.redis.enabled=" + redisEnabled)
                .withBean(RedissonClient.class, () -> mock(RedissonClient.class)).run(context -> {
            var jobs = context.getBean(com.yicore.engine.mapper.YcExecutionJobMapper.class);
            when(jobs.lockAdmission()).thenReturn(1);
            when(jobs.selectByDedupKeyCurrent("a".repeat(64)))
                    .thenReturn(new com.yicore.engine.domain.po.YcExecutionJob());
            var failure = assertThrows(com.yicore.engine.exception.EnginePlatformException.class,
                    () -> context.getBean(YcIdempotencyStore.class).tryBegin("a".repeat(64),
                            new com.yicore.engine.execute.IdempotencyRecord(), java.time.Duration.ofHours(1)));
            assertEquals(com.yicore.engine.exception.EngineErrorCode.CONCURRENT_MODIFICATION, failure.code());
        });
    }

    @Test
    void redisDisabledSelectsDbBackedStore() {
        // Redis 关闭形态使用 DB 后端：进程内实现多实例各自幂等，重复投递会重复执行
        contextRunner
                .withPropertyValues("yicore.redis.enabled=false")
                .run(context -> {
                    assertEquals(1, context.getBeansOfType(YcIdempotencyStore.class).size());
                    assertInstanceOf(CrossModeYcIdempotencyStore.class,
                            context.getBean(YcIdempotencyStore.class));
                });
    }

    @Test
    void missingRedisPropertySelectsDbBackedStore() {
        contextRunner.run(context -> assertInstanceOf(
                CrossModeYcIdempotencyStore.class,
                context.getBean(YcIdempotencyStore.class)));
    }

    @Test
    void redisEnabledStillGuardsCrossModeAdmission() {
        contextRunner
                .withPropertyValues("yicore.redis.enabled=true")
                .withBean(RedissonClient.class, () -> mock(RedissonClient.class))
                .run(context -> {
                    assertEquals(1, context.getBeansOfType(YcIdempotencyStore.class).size());
                    assertInstanceOf(CrossModeYcIdempotencyStore.class,
                            context.getBean(YcIdempotencyStore.class));
                    org.redisson.api.RBucket<String> bucket = mock(org.redisson.api.RBucket.class);
                    when(context.getBean(RedissonClient.class).<String>getBucket(
                            "yc:exec:idem:" + "b".repeat(64), org.redisson.client.codec.StringCodec.INSTANCE))
                            .thenReturn(bucket);
                    when(bucket.get()).thenReturn("{\"execId\":321,\"status\":\"ACCEPTED\"}");
                    assertEquals(321L, context.getBean(YcIdempotencyStore.class)
                            .getForAdmission("b".repeat(64)).getExecId());
                });
    }
}
