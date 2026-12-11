/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.job.xxl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.util.StringUtils;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/**
 * XXL Admin 控制台 HTTP 客户端（反向同步 JobInfo）。
 * <p>
 * 默认路径对齐 xxl-job-admin 2.4.x 表单接口（非 executor OpenAPI）：
 * <ul>
 *   <li>{@code POST /login} — userName/password → Cookie {@code XXL_JOB_LOGIN_IDENTITY}</li>
 *   <li>{@code POST /jobinfo/add|update|remove|start|stop}</li>
 * </ul>
 * 路径可通过 {@link XxlJobAdminProperties} 覆盖。响应体按 {@code ReturnT} JSON：
 * {@code {code:200, msg, content}} 解析；add 成功时 content 为新建 id 字符串。
 * <p>
 * 注意：官方控制台接口需登录态；accessToken 主要用于执行器注册通信，这里也作为可选请求头附带。
 */
public class XxlJobAdminClient {

    private static final Logger log = LoggerFactory.getLogger(XxlJobAdminClient.class);

    public static final String COOKIE_LOGIN = "XXL_JOB_LOGIN_IDENTITY";
    public static final String HEADER_ACCESS_TOKEN = "XXL-JOB-ACCESS-TOKEN";

    private final XxlJobAdminProperties props;
    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;
    private final AtomicReference<String> loginCookie = new AtomicReference<>();

    public XxlJobAdminClient(XxlJobAdminProperties props) {
        this(props, defaultRestTemplate(props), new ObjectMapper());
    }

    public XxlJobAdminClient(XxlJobAdminProperties props, RestTemplate restTemplate, ObjectMapper objectMapper) {
        this.props = Objects.requireNonNull(props, "props");
        this.restTemplate = Objects.requireNonNull(restTemplate, "restTemplate");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
    }

    private static RestTemplate defaultRestTemplate(XxlJobAdminProperties props) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(props.getConnectTimeoutMs());
        factory.setReadTimeout(props.getReadTimeoutMs());
        return new RestTemplate(factory);
    }

    /**
     * 新增 JobInfo，返回 XXL 任务 id。
     */
    public long addJob(JobInfoForm form) {
        ensureLogin();
        MultiValueMap<String, String> body = toForm(form, false);
        AdminResult result = postForm(props.getAddPath(), body);
        if (!result.success()) {
            throw new XxlAdminException("jobinfo/add 失败: " + result.msg());
        }
        if (!StringUtils.hasText(result.content())) {
            throw new XxlAdminException("jobinfo/add 成功但无 content(id)");
        }
        try {
            return Long.parseLong(result.content().trim());
        } catch (NumberFormatException e) {
            throw new XxlAdminException("jobinfo/add content 非数字 id: " + result.content());
        }
    }

    /**
     * 更新已有 JobInfo（form.id 必填）。
     */
    public void updateJob(JobInfoForm form) {
        if (form == null || form.id() == null) {
            throw new IllegalArgumentException("update 需要 id");
        }
        ensureLogin();
        MultiValueMap<String, String> body = toForm(form, true);
        AdminResult result = postForm(props.getUpdatePath(), body);
        if (!result.success()) {
            throw new XxlAdminException("jobinfo/update 失败: " + result.msg());
        }
    }

    public void removeJob(long id) {
        ensureLogin();
        MultiValueMap<String, String> body = new LinkedMultiValueMap<>();
        body.add("id", String.valueOf(id));
        AdminResult result = postForm(props.getRemovePath(), body);
        if (!result.success()) {
            throw new XxlAdminException("jobinfo/remove 失败: " + result.msg());
        }
    }

    public void startJob(long id) {
        ensureLogin();
        MultiValueMap<String, String> body = new LinkedMultiValueMap<>();
        body.add("id", String.valueOf(id));
        AdminResult result = postForm(props.getStartPath(), body);
        if (!result.success()) {
            throw new XxlAdminException("jobinfo/start 失败: " + result.msg());
        }
    }

    public void stopJob(long id) {
        ensureLogin();
        MultiValueMap<String, String> body = new LinkedMultiValueMap<>();
        body.add("id", String.valueOf(id));
        AdminResult result = postForm(props.getStopPath(), body);
        if (!result.success()) {
            throw new XxlAdminException("jobinfo/stop 失败: " + result.msg());
        }
    }

    /** 单页条数；同 group 历史任务超过一页时必须翻页，否则目标 job 会被误判为不存在。 */
    private static final int PAGE_SIZE = 100;
    /** 翻页上限，防止 Admin 异常返回导致死循环。 */
    private static final int MAX_PAGES = 100;

    public List<Long> findJobIds(int jobGroup, String jobDesc) {
        List<Long> matches = new ArrayList<>();
        for (JsonNode row : findJobRows(jobGroup, jobDesc)) {
            JsonNode id = row.get("id");
            JsonNode group = row.get("jobGroup");
            JsonNode description = row.get("jobDesc");
            if (id != null && id.canConvertToLong()
                    && group != null && group.asInt() == jobGroup
                    && description != null && Objects.equals(description.asText(), jobDesc)) {
                matches.add(id.longValue());
            }
        }
        return List.copyOf(matches);
    }

    /** 按不可变 ID 核对配置；不按可漂移的组/描述过滤，避免把配置漂移当作任务删除。 */
    public JobInfoState findJob(long id) {
        JobInfoState match = null;
        for (JsonNode row : findJobRows(0, "")) {
            JsonNode rowId = row.get("id");
            if (rowId == null || !rowId.isIntegralNumber() || !rowId.canConvertToLong()) {
                throw new XxlAdminException("jobinfo/pageList 任务缺少有效 id");
            }
            if (rowId.longValue() != id) continue;
            if (match != null) throw new XxlAdminException("jobinfo/pageList 返回重复 id: " + id);
            List<String> numericFields = List.of("jobGroup", "executorTimeout", "executorFailRetryCount", "triggerStatus");
            for (String field : List.of("jobGroup", "jobDesc", "author", "scheduleType", "scheduleConf",
                    "glueType", "executorHandler", "executorParam", "executorRouteStrategy",
                    "executorBlockStrategy", "misfireStrategy", "executorTimeout", "executorFailRetryCount",
                    "triggerStatus")) {
                if (!row.has(field)) throw new XxlAdminException("jobinfo/pageList 任务缺少字段: " + field);
                if (!numericFields.contains(field) && !row.get(field).isTextual() && !row.get(field).isNull()) {
                    throw new XxlAdminException("jobinfo/pageList 任务字段非文本: " + field);
                }
            }
            for (String field : numericFields) {
                if (!row.get(field).isIntegralNumber() || !row.get(field).canConvertToInt()) {
                    throw new XxlAdminException("jobinfo/pageList 任务字段非整数: " + field);
                }
            }
            int triggerStatus = row.get("triggerStatus").intValue();
            if (triggerStatus != 0 && triggerStatus != 1) {
                throw new XxlAdminException("jobinfo/pageList triggerStatus 无效: " + triggerStatus);
            }
            JobInfoForm form = JobInfoForm.builder().id(id).jobGroup(row.get("jobGroup").intValue())
                    .jobDesc(row.get("jobDesc").asText("")).author(row.get("author").asText(""))
                    .scheduleType(row.get("scheduleType").asText("")).scheduleConf(row.get("scheduleConf").asText(""))
                    .glueType(row.get("glueType").asText("")).executorHandler(row.get("executorHandler").asText(""))
                    .executorParam(row.get("executorParam").asText(""))
                    .executorRouteStrategy(row.get("executorRouteStrategy").asText(""))
                    .executorBlockStrategy(row.get("executorBlockStrategy").asText(""))
                    .misfireStrategy(row.get("misfireStrategy").asText(""))
                    .executorTimeout(row.get("executorTimeout").intValue())
                    .executorFailRetryCount(row.get("executorFailRetryCount").intValue())
                    .glueRemark(row.path("glueRemark").asText("")).build();
            match = new JobInfoState(form, triggerStatus);
        }
        return match;
    }

    private List<JsonNode> findJobRows(int jobGroup, String jobDesc) {
        ensureLogin();
        String path = props.getPageListPath();
        List<JsonNode> rows = new ArrayList<>();
        SessionRetry retry = new SessionRetry();
        try {
            for (int page = 0; page < MAX_PAGES; page++) {
                MultiValueMap<String, String> body = new LinkedMultiValueMap<>();
                body.add("start", String.valueOf(page * PAGE_SIZE));
                body.add("length", String.valueOf(PAGE_SIZE));
                body.add("jobGroup", String.valueOf(jobGroup));
                body.add("triggerStatus", "-1");
                body.add("jobDesc", nullToEmpty(jobDesc));

                String response = postAuthenticatedForm(path, body, retry);
                JsonNode data = parseJobPage(response);
                data.forEach(rows::add);
                if (data.size() < PAGE_SIZE) {
                    return List.copyOf(rows);
                }
            }
            throw new XxlAdminException("jobinfo/pageList 超过最大分页数，无法确认任务是否存在");
        } catch (XxlAdminException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new XxlAdminException(
                    "调用 Admin " + path + " 失败: " + failure.getMessage(), failure);
        }
    }

    /** 强制重新登录（测试/凭证变更） */
    public void clearSession() {
        loginCookie.set(null);
    }

    void ensureLogin() {
        if (StringUtils.hasText(loginCookie.get())) {
            return;
        }
        login();
    }

    void login() {
        String url = props.primaryAdminBase() + props.getLoginPath();
        MultiValueMap<String, String> body = new LinkedMultiValueMap<>();
        body.add("userName", props.getAdminUsername());
        body.add("password", props.getAdminPassword());

        HttpHeaders headers = baseHeaders(false);
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        ResponseEntity<String> resp = restTemplate.postForEntity(url, new HttpEntity<>(body, headers), String.class);

        AdminResult result = parseReturnT(resp.getBody());
        if (!result.success()) {
            throw new XxlAdminException("Admin 登录失败: " + result.msg());
        }
        String cookie = extractLoginCookie(resp.getHeaders());
        if (!StringUtils.hasText(cookie)) {
            // 部分部署把 identity 放 content；多数为 Set-Cookie
            log.warn("登录成功但未拿到 Set-Cookie {}，后续请求可能失败", COOKIE_LOGIN);
        } else {
            loginCookie.set(cookie);
            log.debug("XXL Admin 登录成功，已缓存 cookie");
        }
    }

    private static MultiValueMap<String, String> toForm(JobInfoForm form, boolean includeId) {
        MultiValueMap<String, String> body = new LinkedMultiValueMap<>();
        if (includeId && form.id() != null) {
            body.add("id", String.valueOf(form.id()));
        }
        body.add("jobGroup", String.valueOf(form.jobGroup()));
        body.add("jobDesc", nullToEmpty(form.jobDesc()));
        body.add("author", nullToEmpty(form.author()));
        body.add("scheduleType", nullToEmpty(form.scheduleType()));
        body.add("scheduleConf", nullToEmpty(form.scheduleConf()));
        body.add("glueType", nullToEmpty(form.glueType()));
        body.add("executorHandler", nullToEmpty(form.executorHandler()));
        body.add("executorParam", nullToEmpty(form.executorParam()));
        body.add("executorRouteStrategy", nullToEmpty(form.executorRouteStrategy()));
        body.add("executorBlockStrategy", nullToEmpty(form.executorBlockStrategy()));
        body.add("misfireStrategy", nullToEmpty(form.misfireStrategy()));
        body.add("executorTimeout", String.valueOf(form.executorTimeout()));
        body.add("executorFailRetryCount", String.valueOf(form.executorFailRetryCount()));
        body.add("glueRemark", nullToEmpty(form.glueRemark()));
        if (form.alarmEmail() != null) {
            body.add("alarmEmail", form.alarmEmail());
        }
        if (form.childJobId() != null) {
            body.add("childJobId", form.childJobId());
        }
        return body;
    }

    private AdminResult postForm(String path, MultiValueMap<String, String> body) {
        return parseReturnT(postAuthenticatedForm(path, body, new SessionRetry()));
    }

    private static final class SessionRetry {
        private boolean refreshed;
    }

    private String postAuthenticatedForm(String path, MultiValueMap<String, String> body, SessionRetry retry) {
        String url = props.primaryAdminBase() + path;
        try {
            for (int attempt = 0; attempt < 2; attempt++) {
                HttpHeaders headers = baseHeaders(true);
                headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
                ResponseEntity<String> resp;
                try {
                    resp = restTemplate.postForEntity(url, new HttpEntity<>(body, headers), String.class);
                } catch (HttpStatusCodeException failure) {
                    if (failure.getStatusCode().value() != 401) {
                        throw failure;
                    }
                    resp = new ResponseEntity<>(failure.getResponseBodyAsString(),
                            failure.getResponseHeaders(), failure.getStatusCode());
                }
                if (!looksLikeAuthFailure(resp)) {
                    return resp.getBody();
                }
                clearSession();
                if (retry.refreshed) {
                    break;
                }
                retry.refreshed = true;
                log.info("Admin 会话失效，重新登录后重试 {}", path);
                login();
            }
            throw new XxlAdminException("Admin 会话失效，重新登录后仍失败: " + path);
        } catch (XxlAdminException e) {
            throw e;
        } catch (Exception e) {
            throw new XxlAdminException("调用 Admin " + path + " 失败: " + e.getMessage(), e);
        }
    }

    private boolean looksLikeAuthFailure(ResponseEntity<String> resp) {
        if (resp.getStatusCode().value() == 401 || resp.getStatusCode().is3xxRedirection()) {
            return true;
        }
        String body = resp.getBody();
        if (!StringUtils.hasText(body)) {
            return false;
        }
        String trimmed = body.trim();
        if (trimmed.startsWith("<")) {
            return trimmed.toLowerCase(Locale.ROOT).contains("login");
        }
        AdminResult result = parseReturnT(body);
        String msg = result.msg() == null ? "" : result.msg().toLowerCase(Locale.ROOT);
        return !result.success() && (result.code() == 401 || result.code() == 302
                || msg.contains("unlogin") || msg.contains("please login")
                || msg.contains("not login") || msg.contains("not logged in")
                || msg.contains("login required") || msg.contains("login status is invalid")
                || msg.contains("未登录") || msg.contains("请登录") || msg.contains("请先登录")
                || msg.contains("重新登录"));
    }

    private HttpHeaders baseHeaders(boolean withCookie) {
        HttpHeaders headers = new HttpHeaders();
        if (StringUtils.hasText(props.getAccessToken())) {
            headers.set(HEADER_ACCESS_TOKEN, props.getAccessToken());
        }
        if (withCookie && StringUtils.hasText(loginCookie.get())) {
            headers.add(HttpHeaders.COOKIE, COOKIE_LOGIN + "=" + loginCookie.get());
        }
        return headers;
    }

    static String extractLoginCookie(HttpHeaders headers) {
        if (headers == null) {
            return null;
        }
        List<String> cookies = headers.get(HttpHeaders.SET_COOKIE);
        if (cookies == null) {
            return null;
        }
        for (String c : cookies) {
            if (c == null) {
                continue;
            }
            // XXL_JOB_LOGIN_IDENTITY=xxx; Path=/; ...
            for (String part : c.split(";")) {
                String p = part.trim();
                if (p.startsWith(COOKIE_LOGIN + "=")) {
                    return p.substring((COOKIE_LOGIN + "=").length());
                }
            }
        }
        return null;
    }

    AdminResult parseReturnT(String body) {
        if (!StringUtils.hasText(body)) {
            return new AdminResult(500, "empty body", null);
        }
        String trimmed = body.trim();
        if (!trimmed.startsWith("{")) {
            return new AdminResult(500, "non-json body: " + abbreviate(trimmed), null);
        }
        try {
            JsonNode node = objectMapper.readTree(trimmed);
            int code = node.has("code") ? node.get("code").asInt(500) : 500;
            String msg = node.has("msg") && !node.get("msg").isNull() ? node.get("msg").asText() : null;
            String content = null;
            if (node.has("content") && !node.get("content").isNull()) {
                JsonNode c = node.get("content");
                content = c.isTextual() ? c.asText() : c.toString();
            }
            return new AdminResult(code, msg, content);
        } catch (Exception e) {
            return new AdminResult(500, "parse ReturnT 失败: " + e.getMessage(), null);
        }
    }

    /** 验证单页响应后返回完整任务数据，供精确 ID 和稳定描述两种查询复用。 */
    private JsonNode parseJobPage(String body) {
        if (!StringUtils.hasText(body)) {
            throw new XxlAdminException("jobinfo/pageList 返回空响应");
        }
        try {
            JsonNode root = objectMapper.readTree(body);
            if (root.has("code") && root.get("code").asInt(500) != 200) {
                throw new XxlAdminException("jobinfo/pageList 失败: " + parseReturnT(body).msg());
            }
            JsonNode data = root.get("data");
            if (data == null || !data.isArray()) {
                throw new XxlAdminException("jobinfo/pageList 响应缺少 data 数组");
            }
            return data;
        } catch (XxlAdminException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new XxlAdminException(
                    "解析 jobinfo/pageList 响应失败: " + failure.getMessage(), failure);
        }
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    private static String abbreviate(String s) {
        return s.length() <= 120 ? s : s.substring(0, 120) + "...";
    }

    /** JobInfo 表单字段（子集，够 CRUD） */
    public record JobInfoForm(
            Long id,
            int jobGroup,
            String jobDesc,
            String author,
            String scheduleType,
            String scheduleConf,
            String glueType,
            String executorHandler,
            String executorParam,
            String executorRouteStrategy,
            String executorBlockStrategy,
            String misfireStrategy,
            int executorTimeout,
            int executorFailRetryCount,
            String glueRemark,
            String alarmEmail,
            String childJobId
    ) {
        public static Builder builder() {
            return new Builder();
        }

        public static final class Builder {
            private Long id;
            private int jobGroup = 1;
            private String jobDesc;
            private String author = "yicore";
            private String scheduleType = "CRON";
            private String scheduleConf;
            private String glueType = "BEAN";
            private String executorHandler = "yicoreChainHandler";
            private String executorParam;
            private String executorRouteStrategy = "FIRST";
            private String executorBlockStrategy = "SERIAL_EXECUTION";
            private String misfireStrategy = "DO_NOTHING";
            private int executorTimeout;
            private int executorFailRetryCount;
            private String glueRemark = "GLUE代码初始化";
            private String alarmEmail;
            private String childJobId;

            public Builder id(Long id) {
                this.id = id;
                return this;
            }

            public Builder jobGroup(int jobGroup) {
                this.jobGroup = jobGroup;
                return this;
            }

            public Builder jobDesc(String jobDesc) {
                this.jobDesc = jobDesc;
                return this;
            }

            public Builder author(String author) {
                this.author = author;
                return this;
            }

            public Builder scheduleType(String scheduleType) {
                this.scheduleType = scheduleType;
                return this;
            }

            public Builder scheduleConf(String scheduleConf) {
                this.scheduleConf = scheduleConf;
                return this;
            }

            public Builder glueType(String glueType) {
                this.glueType = glueType;
                return this;
            }

            public Builder executorHandler(String executorHandler) {
                this.executorHandler = executorHandler;
                return this;
            }

            public Builder executorParam(String executorParam) {
                this.executorParam = executorParam;
                return this;
            }

            public Builder executorRouteStrategy(String executorRouteStrategy) {
                this.executorRouteStrategy = executorRouteStrategy;
                return this;
            }

            public Builder executorBlockStrategy(String executorBlockStrategy) {
                this.executorBlockStrategy = executorBlockStrategy;
                return this;
            }

            public Builder misfireStrategy(String misfireStrategy) {
                this.misfireStrategy = misfireStrategy;
                return this;
            }

            public Builder executorTimeout(int executorTimeout) {
                this.executorTimeout = executorTimeout;
                return this;
            }

            public Builder executorFailRetryCount(int executorFailRetryCount) {
                this.executorFailRetryCount = executorFailRetryCount;
                return this;
            }

            public Builder glueRemark(String glueRemark) {
                this.glueRemark = glueRemark;
                return this;
            }

            public Builder alarmEmail(String alarmEmail) {
                this.alarmEmail = alarmEmail;
                return this;
            }

            public Builder childJobId(String childJobId) {
                this.childJobId = childJobId;
                return this;
            }

            public JobInfoForm build() {
                return new JobInfoForm(id, jobGroup, jobDesc, author, scheduleType, scheduleConf,
                        glueType, executorHandler, executorParam, executorRouteStrategy,
                        executorBlockStrategy, misfireStrategy, executorTimeout, executorFailRetryCount,
                        glueRemark, alarmEmail, childJobId);
            }
        }
    }

    public record AdminResult(int code, String msg, String content) {
        public boolean success() {
            return code == 200;
        }
    }

    public record JobInfoState(JobInfoForm form, int triggerStatus) {
        public boolean matches(JobInfoForm desired) {
            var actual = toForm(form, true);
            var expected = toForm(desired, true);
            // XXL 2.4.x update does not persist this creation-only remark.
            expected.remove("glueRemark");
            return expected.entrySet().stream()
                    .allMatch(field -> Objects.equals(field.getValue(), actual.get(field.getKey())));
        }
    }

    public static class XxlAdminException extends RuntimeException {
        public XxlAdminException(String message) {
            super(message);
        }

        public XxlAdminException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
