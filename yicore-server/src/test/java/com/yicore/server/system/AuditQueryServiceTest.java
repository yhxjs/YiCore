/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.system;

import com.yicore.common.exception.BizException;
import com.yicore.common.security.LoginUser;
import com.yicore.common.security.SecurityContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class AuditQueryServiceTest {
    private static final Instant START = Instant.parse("2026-12-01T00:00:00Z");
    private static final Instant END = Instant.parse("2027-01-01T00:00:00Z");
    private JdbcTemplate jdbc;
    private AuditQueryService service;
    private LoginUser actor;

    @BeforeEach
    void setUp() {
        jdbc = SystemTestDatabase.create();
        jdbc.execute("""
                CREATE TABLE yc_audit_log_archive (
                    id BIGINT, actor_id BIGINT, actor_name VARCHAR(128), action_code VARCHAR(128),
                    resource_type VARCHAR(32), resource_id VARCHAR(128), detail_json TEXT,
                    tenant_id BIGINT, create_time TIMESTAMP, terminal_at TIMESTAMP,
                    archived_at TIMESTAMP, PRIMARY KEY (id, terminal_at))
                """);
        service = new AuditQueryService(jdbc);
        actor = new LoginUser();
        actor.setUserId(1L); actor.setTenantId(1L); actor.setPermissions(Set.of("system:audit:read"));
        SecurityContext.set(actor);
    }

    @AfterEach
    void clear() { SecurityContext.clear(); }

    @Test
    void mergesBothTiersWithHalfOpenBoundariesAndTenantIsolation() {
        insert(false, 1, 1, START.minusSeconds(1), "admin", "role:update");
        insert(false, 2, 1, START, "admin", "role:update");
        insert(false, 3, 1, END, "admin", "role:update");
        insert(true, 4, 1, START, "admin", "role:update");
        insert(true, 5, 1, END.minusSeconds(1), "admin", "role:update");
        insert(true, 6, 1, END, "admin", "role:update");
        insert(false, 7, 2, START.plusSeconds(1), "other", "role:update");
        insert(true, 8, 2, START.plusSeconds(2), "other", "role:update");

        var page = service.list("", 1, 20, START, END);
        assertEquals(3, page.getTotal());
        assertEquals(List.of("5", "4", "2"), page.getList().stream().map(SystemModels.AuditView::id).toList());
        assertEquals("{\"revision\":1}", page.getList().getFirst().details());
        actor.setSuperAdmin(true);
        assertEquals(5, service.list("", 1, 20, START, END).getTotal());
    }

    @Test
    void filtersKeywordsInBothTiersWithoutBroadeningTenantScope() {
        insert(false, 1, 1, START, "match-user", "role:update");
        insert(true, 2, 1, START, "admin", "match-action");
        insert(true, 3, 1, START, "admin", "role:update");
        insert(false, 4, 2, START, "match-user", "match-action");
        insert(true, 5, 2, START, "match-user", "match-action");

        assertEquals(List.of("2", "1"), service.list(" match ", 1, 20, START, END)
                .getList().stream().map(SystemModels.AuditView::id).toList());
        assertEquals(0, service.list("' OR 1=1 --", 1, 20, START, END).getTotal());
        actor.setPermissions(Set.of());
        assertEquals(403, assertThrows(BizException.class, () -> service.list("", 1, 20, START, END)).getCode());
    }

    @Test
    void paginatesTheMergedResultInStableOrderAndCapsPageSize() {
        for (int id = 1; id <= 205; id++) insert(id % 2 == 0, id, 1, START, "admin", "role:update");

        var first = service.list(null, 1, 500, START, END);
        var second = service.list("", 2, 100, START, END);
        var last = service.list("", 3, 100, START, END);
        assertEquals(205, first.getTotal());
        assertEquals(100, first.getSize());
        assertEquals(100, first.getList().size());
        assertEquals("205", first.getList().getFirst().id());
        assertEquals("106", first.getList().getLast().id());
        assertEquals("105", second.getList().getFirst().id());
        assertEquals("6", second.getList().getLast().id());
        assertEquals(List.of("5", "4", "3", "2", "1"), last.getList().stream().map(SystemModels.AuditView::id).toList());
        assertTrue(service.list("", Integer.MAX_VALUE, 100, START, END).getList().isEmpty());
        assertEquals(1, service.list("", 0, 0, START, END).getSize());
    }

    @Test
    void defaultsToThirtyDaysAndRejectsEmptyReversedOrOversizedRanges() {
        Instant now = Instant.now();
        insert(false, 1, 1, now.minus(Duration.ofDays(29)), "admin", "role:update");
        insert(true, 2, 1, now.minus(Duration.ofDays(31)), "admin", "role:update");
        assertEquals(List.of("1"), service.list("", 1, 20).getList().stream().map(SystemModels.AuditView::id).toList());

        insert(false, 3, 1, END.minus(Duration.ofDays(30)), "admin", "role:update");
        insert(true, 4, 1, END.minus(Duration.ofDays(30)).minusSeconds(1), "admin", "role:update");
        assertTrue(service.list("", 1, 20, null, END).getList().stream().anyMatch(row -> row.id().equals("3")));
        assertTrue(service.list("", 1, 20, null, END).getList().stream().noneMatch(row -> row.id().equals("4")));
        assertDoesNotThrow(() -> service.list("", 1, 20, START, END));
        for (Instant invalidEnd : List.of(START, START.minusSeconds(1), END.plusSeconds(1))) {
            assertEquals(400, assertThrows(BizException.class,
                    () -> service.list("", 1, 20, START, invalidEnd)).getCode());
        }
    }

    private void insert(boolean archived, long id, long tenantId, Instant at, String name, String action) {
        String table = archived ? "yc_audit_log_archive" : "yc_audit_log";
        jdbc.update("INSERT INTO " + table
                        + " (id, actor_id, actor_name, action_code, resource_type, resource_id, detail_json, tenant_id, create_time"
                        + (archived ? ", terminal_at, archived_at) VALUES (?, 1, ?, ?, 'ROLE', '100', ?, ?, ?, ?, ?)"
                        : ") VALUES (?, 1, ?, ?, 'ROLE', '100', ?, ?, ?)"),
                archived ? new Object[]{id, name, action, "{\"revision\":1}", tenantId, Timestamp.from(at), Timestamp.from(at), Timestamp.from(END)}
                        : new Object[]{id, name, action, "{\"revision\":1}", tenantId, Timestamp.from(at)});
    }
}
