/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.config;

import com.yicore.common.cache.CacheOpsHolder;
import com.yicore.common.cache.MemoryCacheOps;
import com.yicore.common.job.JobHandler;
import com.yicore.common.job.JobScheduler;
import com.yicore.common.job.LocalCronJobScheduler;
import com.yicore.common.job.NoOpJobScheduler;
import com.yicore.common.ws.NoOpWsHub;
import com.yicore.common.ws.WsHub;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;
import java.util.Locale;

/**
 * 核心基础设施启动装配：默认 {@link NoOpWsHub}；JobScheduler 由 {@code yicore.job.provider} 决定；
 * redis 关闭时使用 {@link MemoryCacheOps}。
 * <p>
 * {@code provider=xxl} 时本类不注册 JobScheduler，改由 {@code yicore-job-xxl} 自动配置提供，
 * 避免与 AutoConfiguration 双 Bean。
 */
@Configuration
public class YicoreBootstrapConfig {

    private static final Logger log = LoggerFactory.getLogger(YicoreBootstrapConfig.class);

    @Value("${yicore.redis.enabled:false}")
    private boolean redisEnabled;

    @Value("${yicore.redis.password:}")
    private String redisPassword;

    @Value("${yicore.registry.cluster-sync.enabled:false}")
    private boolean clusterSyncEnabled;

    @Value("${yicore.security.cookie-secure:false}")
    private boolean cookieSecure;

    @Value("${yicore.deployment.mode:development}")
    private String deploymentMode;

    @Value("${springdoc.api-docs.enabled:false}")
    private boolean swaggerEnabled;

    @jakarta.annotation.PostConstruct
    void validateRedisConsistency() {
        String normalizedDeploymentMode = deploymentMode == null
                ? "development"
                : deploymentMode.trim().toLowerCase(Locale.ROOT);
        if (!normalizedDeploymentMode.equals("development")
                && !normalizedDeploymentMode.equals("production")) {
            throw new IllegalStateException(
                    "yicore.deployment.mode 只支持 development 或 production，当前值: "
                            + deploymentMode);
        }
        if (normalizedDeploymentMode.equals("production") && !cookieSecure) {
            throw new IllegalStateException(
                    "生产部署必须启用 yicore.security.cookie-secure=true；"
                            + "请设置 YICORE_COOKIE_SECURE=true 后再启动");
        }
        if (clusterSyncEnabled && !redisEnabled) {
            throw new IllegalStateException(
                    "yicore.registry.cluster-sync.enabled=true requires yicore.redis.enabled=true; "
                            + "cluster sync events need a real Redis-backed CacheOps, otherwise "
                            + "cross-instance registry sync silently degrades to periodic reconciliation only");
        }
        if (redisEnabled && (redisPassword == null || redisPassword.isBlank())) {
            log.warn("yicore.redis.enabled=true 但未设置 yicore.redis.password：无认证 Redis 在共享网络下"
                    + "可被任意可达客户端写入幂等键，请为 Redis 配置密码（本地隔离环境可忽略）");
        }
        if (swaggerEnabled) {
            log.warn("OpenAPI/swagger-ui is ENABLED: API contracts (including the webhook encrypted "
                    + "envelope format) are readable WITHOUT authentication. This is for local "
                    + "development only; production must keep YICORE_SWAGGER_ENABLED=false.");
        }
        if (System.getenv("YICORE_COOKIE_SECURE") == null
                && normalizedDeploymentMode.equals("development")) {
            log.warn("YICORE_COOKIE_SECURE 未显式设置（当前 yicore.security.cookie-secure={}）："
                    + "HTTPS/TLS 生产部署必须显式设为 true，且反向代理需透传 X-Forwarded-Proto", cookieSecure);
        }
    }

    private LocalCronJobScheduler localCronJobScheduler;

    @Bean
    public WsHub wsHub() {
        return new NoOpWsHub();
    }

    /**
     * {@code yicore.job.provider=local} → {@link LocalCronJobScheduler}。
     */
    @Bean
    @ConditionalOnProperty(prefix = "yicore.job", name = "provider", havingValue = "local")
    public JobScheduler localJobScheduler(
            @Autowired(required = false) JobHandler jobHandler,
            @Value("${yicore.job.local.worker-threads:4}") int workerThreads,
            @Value("${yicore.job.local.queue-capacity:100}") int queueCapacity,
            @Value("${yicore.job.local.execution-timeout-ms:300000}") long executionTimeoutMs) {
        if (jobHandler == null) {
            throw new IllegalStateException(
                    "yicore.job.provider=local 但未注册任何 JobHandler Bean：本地调度将无法执行任何任务。"
                            + "请注册 JobHandler 实现，或改用 yicore.job.provider=none / xxl");
        }
        localCronJobScheduler = new LocalCronJobScheduler(
                jobHandler, workerThreads, queueCapacity, Duration.ofMillis(executionTimeoutMs));
        log.info("yicore.job.provider=local → LocalCronJobScheduler");
        return localCronJobScheduler;
    }

    /**
     * 默认 / {@code none}：NoOp。不匹配 {@code xxl}/{@code local}，避免抢先创建挡住自动配置。
     */
    @Bean
    @ConditionalOnProperty(prefix = "yicore.job", name = "provider", havingValue = "none", matchIfMissing = true)
    public JobScheduler noOpJobScheduler() {
        log.info("yicore.job.provider=none → NoOpJobScheduler");
        return new NoOpJobScheduler();
    }

    @PreDestroy
    public void shutdownLocalCron() {
        if (localCronJobScheduler != null) {
            localCronJobScheduler.shutdown();
        }
    }

    @jakarta.annotation.PostConstruct
    public void initCacheOps() {
        if (!redisEnabled) {
            CacheOpsHolder.set(new MemoryCacheOps());
            log.info("yicore.redis.enabled=false → CacheOpsHolder = MemoryCacheOps");
        } else {
            log.info("yicore.redis.enabled=true → CacheOps 由 RedisConfiguration 装配");
        }
    }
}
