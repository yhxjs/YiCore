/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.job.xxl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yicore.common.job.JobSyncResult;
import com.yicore.common.job.JobTriggerSpec;
import com.yicore.common.job.JobProvider;
import com.yicore.common.job.JobScheduler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * XXL 版 {@link com.yicore.common.job.JobScheduler}：把奕枢触发配置反向同步到 XXL Admin。
 * <p>
 * 本地维护 jobKey → xxlJobId 映射（进程内），并支持从 {@link JobTriggerSpec#getXxlJobId()} 恢复。
 */
public class XxlJobScheduler implements JobScheduler {

    private static final Logger log = LoggerFactory.getLogger(XxlJobScheduler.class);

    private final XxlJobAdminClient adminClient;
    private final XxlJobAdminProperties props;
    private final ObjectMapper objectMapper;
    private final ConcurrentHashMap<String, Long> keyToXxlId = new ConcurrentHashMap<>();

    public XxlJobScheduler(XxlJobAdminClient adminClient, XxlJobAdminProperties props) {
        this(adminClient, props, new ObjectMapper());
    }

    public XxlJobScheduler(XxlJobAdminClient adminClient, XxlJobAdminProperties props, ObjectMapper objectMapper) {
        this.adminClient = Objects.requireNonNull(adminClient, "adminClient");
        this.props = Objects.requireNonNull(props, "props");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
    }

    @Override
    public JobProvider provider() {
        return JobProvider.XXL;
    }

    @Override
    public JobSyncResult schedule(JobTriggerSpec spec) {
        validate(spec);
        Long existing = resolveKnownId(spec);
        try {
            if (existing == null) {
                existing = resolveUniqueExternalId(spec);
            }
            String executorParam = buildExecutorParam(spec);
            XxlJobAdminClient.JobInfoForm form = baseForm(spec, executorParam)
                    .id(existing)
                    .build();

            long xxlId;
            if (existing == null) {
                xxlId = adminClient.addJob(form);
                log.info("XXL addJob ok jobKey={} xxlId={}", spec.getJobKey(), xxlId);
            } else {
                form = baseForm(spec, executorParam).id(existing).build();
                adminClient.updateJob(form);
                xxlId = existing;
                log.info("XXL updateJob ok jobKey={} xxlId={}", spec.getJobKey(), xxlId);
            }
            putMapping(spec.getJobKey(), xxlId);
            spec.setXxlJobId(xxlId);

            // 启停：paused → stop，否则 start
            if (spec.isPaused()) {
                adminClient.stopJob(xxlId);
            } else {
                adminClient.startJob(xxlId);
            }
            return JobSyncResult.synced(xxlId);
        } catch (Exception e) {
            log.warn("XXL schedule 失败 jobKey={}: {}", spec.getJobKey(), e.getMessage(), e);
            Long keep = existing != null ? existing : resolveKnownId(spec);
            if (keep != null && StringUtils.hasText(spec.getJobKey())) {
                putMapping(spec.getJobKey(), keep);
            }
            return JobSyncResult.failed(keep, e.getMessage());
        }
    }

    @Override
    public JobSyncResult update(JobTriggerSpec spec) {
        validate(spec);
        Long existing = resolveKnownId(spec);
        try {
            String executorParam = buildExecutorParam(spec);
            if (existing == null) existing = resolveUniqueExternalId(spec);
            XxlJobAdminClient.JobInfoState remote = existing == null ? null : adminClient.findJob(existing);
            if (existing != null && remote == null) {
                existing = resolveUniqueExternalId(spec);
                remote = existing == null ? null : adminClient.findJob(existing);
            }
            var desired = baseForm(spec, executorParam).id(existing).build();
            if (remote == null) {
                existing = adminClient.addJob(desired);
                if (spec.isPaused()) adminClient.stopJob(existing);
                else adminClient.startJob(existing);
            } else {
                // Admin update cannot change execution mode; do not report a false repair.
                if (!Objects.equals(remote.form().glueType(), desired.glueType())) {
                    throw new XxlJobAdminClient.XxlAdminException(
                            "XXL glueType 已漂移，请在 Admin 人工恢复为 " + desired.glueType());
                }
                if (!remote.matches(desired)) adminClient.updateJob(desired);
                if (remote.triggerStatus() != (spec.isPaused() ? 0 : 1)) {
                    if (spec.isPaused()) adminClient.stopJob(existing);
                    else adminClient.startJob(existing);
                }
            }
            putMapping(spec.getJobKey(), existing);
            spec.setXxlJobId(existing);
            return JobSyncResult.synced(existing);
        } catch (Exception e) {
            log.warn("XXL reconcile 失败 jobKey={}: {}", spec.getJobKey(), e.getMessage(), e);
            Long keep = existing != null ? existing : resolveKnownId(spec);
            if (keep != null) putMapping(spec.getJobKey(), keep);
            return JobSyncResult.failed(keep, e.getMessage());
        }
    }

    @Override
    public void pause(String jobKey) {
        requireKey(jobKey);
        Long id = keyToXxlId.get(jobKey);
        if (id == null) {
            throw new IllegalArgumentException("unknown jobKey (no xxl mapping): " + jobKey);
        }
        adminClient.stopJob(id);
        log.info("XXL pause/stop jobKey={} xxlId={}", jobKey, id);
    }

    @Override
    public void resume(String jobKey) {
        requireKey(jobKey);
        Long id = keyToXxlId.get(jobKey);
        if (id == null) {
            throw new IllegalArgumentException("unknown jobKey (no xxl mapping): " + jobKey);
        }
        adminClient.startJob(id);
        log.info("XXL resume/start jobKey={} xxlId={}", jobKey, id);
    }

    @Override
    public void remove(JobTriggerSpec spec) {
        requireTriggerId(spec);
        Long id = spec.getXxlJobId() != null ? spec.getXxlJobId() : resolveUniqueExternalId(spec);
        if (id == null) return;
        adminClient.removeJob(id);
        keyToXxlId.entrySet().removeIf(entry -> entry.getValue().equals(id));
    }

    public Long getMappedXxlJobId(String jobKey) {
        return keyToXxlId.get(jobKey);
    }

    /** 同一外部任务仅保留当前任务键。 */
    public synchronized void putMapping(String jobKey, Long xxlJobId) {
        if (StringUtils.hasText(jobKey) && xxlJobId != null) {
            keyToXxlId.entrySet().removeIf(entry -> entry.getValue().equals(xxlJobId)
                    && !entry.getKey().equals(jobKey));
            keyToXxlId.put(jobKey, xxlJobId);
        }
    }

    private Long resolveKnownId(JobTriggerSpec spec) {
        // A reused display key must never inherit another persistent trigger's ID.
        return spec.getXxlJobId();
    }

    private Long resolveUniqueExternalId(JobTriggerSpec spec) {
        return resolveExternalDescription(externalDescription(spec));
    }

    private Long resolveExternalDescription(String description) {
        List<Long> matches = adminClient.findJobIds(props.getJobGroup(), description);
        if (matches.size() > 1) {
            throw new XxlJobAdminClient.XxlAdminException(
                    "multiple XXL jobs match identity=" + description);
        }
        return matches.isEmpty() ? null : matches.getFirst();
    }

    private XxlJobAdminClient.JobInfoForm.Builder baseForm(JobTriggerSpec spec, String executorParam) {
        return XxlJobAdminClient.JobInfoForm.builder()
                .jobGroup(props.getJobGroup())
                .jobDesc(externalDescription(spec))
                .author(props.getAuthor())
                .scheduleType("CRON")
                .scheduleConf(spec.getCron())
                .glueType("BEAN")
                .executorHandler(props.getExecutorHandler())
                .executorParam(executorParam)
                .executorRouteStrategy(props.getExecutorRouteStrategy())
                .executorBlockStrategy(props.getExecutorBlockStrategy())
                .misfireStrategy(props.getMisfireStrategy())
                .glueRemark("yicore reverse-sync");
    }

    /**
     * 执行参数：版本信封隔离调度元数据，原样传递业务 paramsJson。
     */
    String buildExecutorParam(JobTriggerSpec spec) {
        try {
            ObjectNode root = objectMapper.createObjectNode();
            root.put("_yicoreExecutorParamVersion", 2);
            ObjectNode trigger = root.putObject("trigger");
            trigger.put("triggerId", spec.getTriggerId());
            trigger.put("jobKey", spec.getJobKey());
            if (StringUtils.hasText(spec.getChainCode())) {
                trigger.put("chainCode", spec.getChainCode());
            }
            if (spec.getChainId() != null) {
                trigger.put("chainId", spec.getChainId());
            }
            if (StringUtils.hasText(spec.getZoneId())) {
                trigger.put("zoneId", spec.getZoneId());
            }
            root.put("paramsJson", spec.getParamsJson());
            return objectMapper.writeValueAsString(root);
        } catch (Exception e) {
            throw new IllegalArgumentException("XXL 执行参数序列化失败", e);
        }
    }

    private static void validate(JobTriggerSpec spec) {
        if (spec == null) {
            throw new IllegalArgumentException("spec is required");
        }
        requireKey(spec.getJobKey());
        requireTriggerId(spec);
        if (!StringUtils.hasText(spec.getCron())) {
            throw new IllegalArgumentException("cron is required");
        }
    }

    private static void requireKey(String jobKey) {
        if (!StringUtils.hasText(jobKey)) {
            throw new IllegalArgumentException("jobKey is required");
        }
    }

    private static void requireTriggerId(JobTriggerSpec spec) {
        if (spec == null || spec.getTriggerId() == null || spec.getTriggerId() <= 0) {
            throw new IllegalArgumentException("persistent triggerId is required");
        }
    }

    private static String externalDescription(JobTriggerSpec spec) {
        requireTriggerId(spec);
        return "yicore-trigger:" + spec.getTriggerId();
    }
}
