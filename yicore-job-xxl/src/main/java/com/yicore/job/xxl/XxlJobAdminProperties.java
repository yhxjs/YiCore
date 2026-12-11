/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.job.xxl;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

/**
 * XXL 执行器 + Admin 反向同步配置（{@code yicore.job.xxl.*}）。
 * <p>
 * Admin 控制台 Web API（需登录 cookie）路径可按部署调整；默认对齐 xxl-job-admin 2.4.x。
 */
@ConfigurationProperties(prefix = "yicore.job.xxl")
@Validated
public class XxlJobAdminProperties {

    /** 调度中心地址，如 http://127.0.0.1:8080/xxl-job-admin */
    @NotBlank
    private String adminAddresses = "http://127.0.0.1:8080/xxl-job-admin";

    /**
     * 执行器/Admin 通信 accessToken。provider=xxl 时必填：留空会导致执行器 9999 端口
     * 无令牌裸奔，任何能触达端口的客户端都可注册/触发任务，因此对齐 admin 凭证的
     * {@code @NotBlank} 策略，绑定阶段直接 fail-fast。
     */
    @NotBlank(message = "provider=xxl 时必须配置非空的 yicore.job.xxl.access-token"
            + "（执行器/Admin 通信令牌；环境变量映射 YICORE_JOB_XXL_ACCESSTOKEN）")
    private String accessToken = "";

    /** 执行器 AppName（需与 Admin 执行器管理一致） */
    @NotBlank
    private String appname = "yicore-executor";

    /** 执行器注册 IP（空则自动） */
    private String ip = "";

    /** 执行器端口，0 表示自动 */
    @Min(0)
    @Max(65535)
    private int port = 9999;

    /** 执行器地址（优先于 ip:port 自动拼） */
    private String address = "";

    private String logPath = "logs/xxl-job/jobhandler";

    @Min(3)
    private int logRetentionDays = 30;

    /** Admin 控制台登录用户（反向同步 JobInfo 用） */
    @NotBlank
    private String adminUsername = "";

    @NotBlank
    private String adminPassword = "";

    /** 执行器组 ID（jobGroup），创建 JobInfo 时必填 */
    @Min(1)
    private int jobGroup = 1;

    /** JobHandler 名，需与 {@link YicoreXxlJobHandler} 上 @XxlJob 一致 */
    @NotBlank
    private String executorHandler = "yicoreChainHandler";

    private String author = "yicore";

    private String executorRouteStrategy = "FIRST";

    private String executorBlockStrategy = "SERIAL_EXECUTION";

    private String misfireStrategy = "DO_NOTHING";

    @Positive
    private int connectTimeoutMs = 5000;

    @Positive
    private int readTimeoutMs = 15000;

    private String loginPath = "/login";
    private String addPath = "/jobinfo/add";
    private String updatePath = "/jobinfo/update";
    private String removePath = "/jobinfo/remove";
    private String startPath = "/jobinfo/start";
    private String stopPath = "/jobinfo/stop";
    private String pageListPath = "/jobinfo/pageList";

    public String getAdminAddresses() {
        return adminAddresses;
    }

    public void setAdminAddresses(String adminAddresses) {
        this.adminAddresses = adminAddresses;
    }

    public String getAccessToken() {
        return accessToken;
    }

    public void setAccessToken(String accessToken) {
        this.accessToken = accessToken;
    }

    public String getAppname() {
        return appname;
    }

    public void setAppname(String appname) {
        this.appname = appname;
    }

    public String getIp() {
        return ip;
    }

    public void setIp(String ip) {
        this.ip = ip;
    }

    public int getPort() {
        return port;
    }

    public void setPort(int port) {
        this.port = port;
    }

    public String getAddress() {
        return address;
    }

    public void setAddress(String address) {
        this.address = address;
    }

    public String getLogPath() {
        return logPath;
    }

    public void setLogPath(String logPath) {
        this.logPath = logPath;
    }

    public int getLogRetentionDays() {
        return logRetentionDays;
    }

    public void setLogRetentionDays(int logRetentionDays) {
        this.logRetentionDays = logRetentionDays;
    }

    public String getAdminUsername() {
        return adminUsername;
    }

    public void setAdminUsername(String adminUsername) {
        this.adminUsername = adminUsername;
    }

    public String getAdminPassword() {
        return adminPassword;
    }

    public void setAdminPassword(String adminPassword) {
        this.adminPassword = adminPassword;
    }

    public int getJobGroup() {
        return jobGroup;
    }

    public void setJobGroup(int jobGroup) {
        this.jobGroup = jobGroup;
    }

    public String getExecutorHandler() {
        return executorHandler;
    }

    public void setExecutorHandler(String executorHandler) {
        this.executorHandler = executorHandler;
    }

    public String getAuthor() {
        return author;
    }

    public void setAuthor(String author) {
        this.author = author;
    }

    public String getExecutorRouteStrategy() {
        return executorRouteStrategy;
    }

    public void setExecutorRouteStrategy(String executorRouteStrategy) {
        this.executorRouteStrategy = executorRouteStrategy;
    }

    public String getExecutorBlockStrategy() {
        return executorBlockStrategy;
    }

    public void setExecutorBlockStrategy(String executorBlockStrategy) {
        this.executorBlockStrategy = executorBlockStrategy;
    }

    public String getMisfireStrategy() {
        return misfireStrategy;
    }

    public void setMisfireStrategy(String misfireStrategy) {
        this.misfireStrategy = misfireStrategy;
    }

    public int getConnectTimeoutMs() {
        return connectTimeoutMs;
    }

    public void setConnectTimeoutMs(int connectTimeoutMs) {
        this.connectTimeoutMs = connectTimeoutMs;
    }

    public int getReadTimeoutMs() {
        return readTimeoutMs;
    }

    public void setReadTimeoutMs(int readTimeoutMs) {
        this.readTimeoutMs = readTimeoutMs;
    }

    public String getLoginPath() {
        return loginPath;
    }

    public void setLoginPath(String loginPath) {
        this.loginPath = loginPath;
    }

    public String getAddPath() {
        return addPath;
    }

    public void setAddPath(String addPath) {
        this.addPath = addPath;
    }

    public String getUpdatePath() {
        return updatePath;
    }

    public void setUpdatePath(String updatePath) {
        this.updatePath = updatePath;
    }

    public String getRemovePath() {
        return removePath;
    }

    public void setRemovePath(String removePath) {
        this.removePath = removePath;
    }

    public String getStartPath() {
        return startPath;
    }

    public void setStartPath(String startPath) {
        this.startPath = startPath;
    }

    public String getStopPath() {
        return stopPath;
    }

    public void setStopPath(String stopPath) {
        this.stopPath = stopPath;
    }

    public String getPageListPath() {
        return pageListPath;
    }

    public void setPageListPath(String pageListPath) {
        this.pageListPath = pageListPath;
    }

    @AssertTrue(message = "admin addresses must be valid HTTP(S) URIs and credentials must not be admin/123456")
    public boolean isAdminConfigurationSafe() {
        if ("admin".equals(adminUsername) && "123456".equals(adminPassword)) {
            return false;
        }
        if (adminAddresses == null || adminAddresses.isBlank()) {
            return true;
        }
        for (String address : adminAddresses.split(",", -1)) {
            if (!isHttpUri(address.trim())) {
                return false;
            }
            if (address.trim().toLowerCase(java.util.Locale.ROOT).startsWith("http:")) {
                // 登录以明文表单 POST 用户名/口令；http 地址下凭据可被同网段观测。
                // 保留本地开发口子（告警不拒启），生产应使用 https。
                org.slf4j.LoggerFactory.getLogger(XxlJobAdminProperties.class)
                        .warn("XXL-JOB admin address uses plaintext HTTP: the login "
                                + "username/password are transmitted in cleartext and can be "
                                + "observed on the network. Use https in production. address={}",
                                address.trim());
            }
        }
        return true;
    }

    private boolean isHttpUri(String address) {
        try {
            URI uri = new URI(address);
            String scheme = uri.getScheme();
            return scheme != null
                    && ("http".equals(scheme.toLowerCase(Locale.ROOT))
                    || "https".equals(scheme.toLowerCase(Locale.ROOT)))
                    && uri.getHost() != null;
        } catch (URISyntaxException ignored) {
            return false;
        }
    }

    public String primaryAdminBase() {
        String raw = adminAddresses == null ? "" : adminAddresses.trim();
        if (raw.contains(",")) {
            raw = raw.split(",")[0].trim();
        }
        while (raw.endsWith("/")) {
            raw = raw.substring(0, raw.length() - 1);
        }
        return raw;
    }
}
