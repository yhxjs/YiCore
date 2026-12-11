/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.component;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.exception.BizException;
import com.yicore.common.security.PermissionGuard;
import com.yicore.engine.trace.ExecutionFinalizationCommand;
import com.yicore.engine.trace.ExecutionFinalizationJournal;
import com.yicore.engine.trace.ExecutionFinalizationQueue;
import com.yicore.engine.trace.TraceStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;

/** Accepts the audit before side effects; completion retries never re-execute the component. */
@Service
public class ComponentExecutionAudit {
    private static final Logger log = LoggerFactory.getLogger(ComponentExecutionAudit.class);
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final ExecutionFinalizationQueue pending;

    public ComponentExecutionAudit(JdbcTemplate jdbc, ObjectMapper json,
            @Value("${yicore.execution.finalization-journal-dir:./data/finalization}") String journalDir) {
        this.jdbc = jdbc;
        this.json = json;
        pending = new ExecutionFinalizationQueue(1_024, 3, this::persist,
                Clock.systemUTC(), new ExecutionFinalizationJournal(Path.of(journalDir).resolve("component-audit")));
    }

    public record Ticket(long auditId, String executionId, int version,
                         ExecutionFinalizationQueue.Reservation reservation) implements AutoCloseable {
        @Override public void close() { reservation.close(); }
    }

    public Ticket begin(String executionId, long componentId, int version, long tenant) {
        var reservation = pending.reserve(executionId);
        if (reservation == null) throw new BizException(503, "组件审计补写队列已满，请稍后重试");
        try {
            var actor = PermissionGuard.requireUser();
            String detail = json.valueToTree(Map.of("executionId", executionId, "version", version,
                    "state", "STARTED")).toString();
            var key = new GeneratedKeyHolder();
            jdbc.update(connection -> {
                var statement = connection.prepareStatement("INSERT INTO yc_audit_log(actor_id, actor_name, "
                        + "action_code, resource_type, resource_id, detail_json, tenant_id) "
                        + "VALUES (?, ?, 'component:execute', 'COMPONENT', ?, ?, ?)", new String[]{"id"});
                statement.setObject(1, actor.getUserId());
                statement.setString(2, actor.getUserName());
                statement.setString(3, Long.toString(componentId));
                statement.setString(4, detail);
                statement.setLong(5, tenant);
                return statement;
            }, key);
            if (key.getKey() == null) throw new IllegalStateException("Component audit identity missing");
            return new Ticket(key.getKey().longValue(), executionId, version, reservation);
        } catch (RuntimeException failure) {
            reservation.close();
            throw failure;
        }
    }

    public void complete(Ticket ticket, boolean success, long durationMs) {
        String detail = json.valueToTree(Map.of("version", ticket.version(), "executionId", ticket.executionId(),
                "state", "COMPLETED", "success", success, "durationMs", durationMs)).toString();
        var command = new ExecutionFinalizationCommand(ticket.executionId(), success, null, detail,
                0, TraceStatus.COMPLETE, Instant.now(), ticket.auditId());
        try {
            if (persist(command)) return;
        } catch (RuntimeException failure) {
            log.warn("Component audit completion deferred executionId={} cause={}",
                    ticket.executionId(), failure.getClass().getSimpleName());
        }
        try {
            if (pending.enqueue(command)) return;
        } catch (RuntimeException failure) {
            log.error("Component audit journal unavailable executionId={} auditId={} cause={}; "
                            + "accepted audit remains STARTED; manual reconciliation required",
                    ticket.executionId(), ticket.auditId(), failure.getClass().getSimpleName());
            return;
        }
        log.error("Component audit completion not queued executionId={} auditId={}; manual reconciliation required",
                ticket.executionId(), ticket.auditId());
    }

    private boolean persist(ExecutionFinalizationCommand command) {
        return persist(command, false) || persist(command, true);
    }

    private boolean persist(ExecutionFinalizationCommand command, boolean archive) {
        String table = archive ? "yc_audit_log_archive" : "yc_audit_log";
        var details = jdbc.queryForList("SELECT detail_json FROM " + table + " WHERE id = ? "
                + "AND action_code = 'component:execute'", String.class, command.componentAuditId());
        if (details.size() != 1) return false;
        String previous = details.getFirst();
        try {
            if (!command.traceId().equals(json.readTree(previous).path("executionId").asText())) return false;
        } catch (java.io.IOException failure) {
            throw new IllegalStateException("Invalid accepted component audit metadata");
        }
        if (command.responseJson().equals(previous)) return true;
        // A database restore can reuse a numeric ID while the local journal survives.
        // Match the execution identity and compare-and-set the row that was inspected.
        return jdbc.update("UPDATE " + table + " SET detail_json = ? WHERE id = ? "
                        + "AND action_code = 'component:execute' AND detail_json = ?",
                command.responseJson(), command.componentAuditId(), previous) == 1;
    }

    @Scheduled(fixedDelayString = "${yicore.execution.finalization-retry-delay-ms:1000}")
    public int retryPending() { return pending.retryPending(); }
}
