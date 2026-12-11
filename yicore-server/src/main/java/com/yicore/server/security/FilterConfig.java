/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 过滤器注册 + 暴露面守卫。
 *
 * <p>JwtAuthFilter 只映射 /api/*；/actuator/* 不在其管辖内，因此用启动期校验
 * 兜底：management.endpoints.web.exposure.include 一旦超出白名单（health 与
 * prometheus 指标抓取）直接拒绝启动，防止 env/heapdump 等端点在无鉴权过滤链
 * 覆盖的情况下默认可达。
 */
@Configuration
public class FilterConfig {

    /**
     * 允许无鉴权暴露的 actuator 端点白名单。
     * prometheus 仅暴露低基数运维指标（OperationalMetrics 白名单标签，无业务标识符），
     * 供无 OTel collector 部署形态抓取；compose 默认将服务端口绑定在回环地址。
     */
    private static final Set<String> ALLOWED_ACTUATOR_EXPOSURE = Set.of("health", "prometheus");

    /** 引擎控制台请求体上限（字节）：与 Webhook 入口的 1MiB 上限对齐防线思路，默认 5MiB。 */
    private static final long DEFAULT_ENGINE_MAX_BODY_BYTES = 5 * 1024 * 1024;

    /** 认证入口请求体上限（字节）：认证 DTO 只需要承载短文本，默认 16 KiB。 */
    private static final long DEFAULT_AUTH_MAX_BODY_BYTES = 16 * 1024;

    @Bean
    public FilterRegistrationBean<ContentLengthLimitFilter> engineBodyLimitFilterRegistration(
            ObjectMapper objectMapper,
            @Value("${yicore.engine.max-body-bytes:" + DEFAULT_ENGINE_MAX_BODY_BYTES + "}")
            long engineMaxBodyBytes) {
        FilterRegistrationBean<ContentLengthLimitFilter> bean = new FilterRegistrationBean<>();
        bean.setFilter(new ContentLengthLimitFilter(engineMaxBodyBytes, objectMapper));
        bean.addUrlPatterns("/api/engine/*");
        // 在 jwtAuthFilter（order=1）之后执行：未认证请求不应先读取可达的请求体。
        bean.setOrder(2);
        bean.setName("engineBodyLimitFilter");
        return bean;
    }

    @Bean
    public FilterRegistrationBean<ContentLengthLimitFilter> authBodyLimitFilterRegistration(
            ObjectMapper objectMapper,
            @Value("${yicore.security.auth-max-body-bytes:" + DEFAULT_AUTH_MAX_BODY_BYTES + "}")
            long authMaxBodyBytes) {
        FilterRegistrationBean<ContentLengthLimitFilter> bean = new FilterRegistrationBean<>();
        bean.setFilter(new ContentLengthLimitFilter(authMaxBodyBytes, objectMapper));
        bean.addUrlPatterns("/api/auth/*");
        bean.addUrlPatterns("/api/system/*");
        // 认证公开端点会被 JwtAuthFilter 跳过；保持相同顺序让所有 /api/auth 请求
        // 在 MVC JSON 解析前经过体积限制。
        bean.setOrder(2);
        bean.setName("authBodyLimitFilter");
        return bean;
    }
    private static final String ACTUATOR_EXPOSURE_PROPERTY =
            "management.endpoints.web.exposure.include";

    @Bean
    public FilterRegistrationBean<JwtAuthFilter> jwtAuthFilterRegistration(
            JwtService jwtService,
            AdminTokenValidator adminTokenValidator,
            Environment environment) {
        validateActuatorExposure(environment);
        FilterRegistrationBean<JwtAuthFilter> bean = new FilterRegistrationBean<>();
        bean.setFilter(new JwtAuthFilter(jwtService, adminTokenValidator));
        bean.addUrlPatterns("/api/*");
        bean.setOrder(1);
        bean.setName("jwtAuthFilter");
        return bean;
    }

    private static void validateActuatorExposure(Environment environment) {
        // Binder 同时读取标量和列表形式的暴露配置。
        Set<String> exposed = new LinkedHashSet<>(Binder.get(environment)
                .bind(ACTUATOR_EXPOSURE_PROPERTY, Bindable.listOf(String.class))
                .orElseGet(List::of));
        exposed.removeIf(String::isBlank);
        if (exposed.isEmpty()) {
            // fail-closed：读不到暴露面配置就无法证明其收敛，拒绝启动而非默认放开
            throw new IllegalStateException(
                    "拒绝启动：无法绑定 management.endpoints.web.exposure.include（未配置或为空）。"
                            + "请显式配置为 health（允许列表: " + ALLOWED_ACTUATOR_EXPOSURE + "）。");
        }
        for (String endpoint : exposed) {
            if (!ALLOWED_ACTUATOR_EXPOSURE.contains(endpoint.trim())) {
                throw new IllegalStateException(
                        "拒绝启动：management.endpoints.web.exposure.include 含未鉴权白名单之外的端点 '"
                                + endpoint.trim() + "'（允许列表: " + ALLOWED_ACTUATOR_EXPOSURE
                                + "）。如需暴露更多端点，请同步扩展 JwtAuthFilter 的鉴权覆盖。");
            }
        }
    }
}
