/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.job.xxl;

import com.xxl.job.core.executor.impl.XxlJobSpringExecutor;
import com.yicore.common.job.JobScheduler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.util.StringUtils;

/**
 * yicore.job.provider=xxl 时装配执行器 + {@link XxlJobScheduler}。
 * <p>
 * 使用 {@code @ConditionalOnProperty}，与 server {@code YicoreBootstrapConfig} 中
 * local/none 分支互斥：本配置仅在 provider=xxl 时提供 {@link JobScheduler} Bean。
 */
@AutoConfiguration
@EnableConfigurationProperties(XxlJobAdminProperties.class)
@ComponentScan(basePackageClasses = YicoreXxlJobHandler.class)
@ConditionalOnProperty(prefix = "yicore.job", name = "provider", havingValue = "xxl")
public class YicoreXxlJobAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(YicoreXxlJobAutoConfiguration.class);

    @Bean
    @ConditionalOnMissingBean
    public XxlJobAdminClient xxlJobAdminClient(XxlJobAdminProperties properties) {
        return new XxlJobAdminClient(properties);
    }

    @Bean
    public JobScheduler xxlJobScheduler(XxlJobAdminClient client, XxlJobAdminProperties properties) {
        log.info("yicore.job.provider=xxl → XxlJobScheduler (admin={})", properties.primaryAdminBase());
        return new XxlJobScheduler(client, properties);
    }

    /**
     * 执行器：向 Admin 注册 appname，接收调度回调。
     * 若 adminAddresses 为空则不创建（避免本地空配启动炸）。
     * accessToken 为空的场景已在属性绑定阶段被 {@code @NotBlank} fail-fast 拦截
     * （provider=xxl 时无令牌的执行器端口等于对内网裸奔），这里可无条件设置。
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "yicore.job.xxl", name = "admin-addresses")
    public XxlJobSpringExecutor xxlJobSpringExecutor(XxlJobAdminProperties properties) {
        if (!StringUtils.hasText(properties.getAdminAddresses())) {
            log.warn("yicore.job.xxl.admin-addresses 为空，跳过 XxlJobSpringExecutor");
            return null;
        }
        XxlJobSpringExecutor executor = new XxlJobSpringExecutor();
        executor.setAdminAddresses(properties.getAdminAddresses());
        executor.setAppname(properties.getAppname());
        executor.setAccessToken(properties.getAccessToken());
        if (StringUtils.hasText(properties.getIp())) {
            executor.setIp(properties.getIp());
        }
        executor.setPort(properties.getPort());
        if (StringUtils.hasText(properties.getAddress())) {
            executor.setAddress(properties.getAddress());
        }
        executor.setLogPath(properties.getLogPath());
        executor.setLogRetentionDays(properties.getLogRetentionDays());
        log.info("XxlJobSpringExecutor appname={} port={}", properties.getAppname(), properties.getPort());
        return executor;
    }
}
