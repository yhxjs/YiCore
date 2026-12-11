/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.security;

import com.yicore.common.exception.BizException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;

/** Shared tenant locks fence ownership changes; at least half the pool stays available for execution I/O. */
@Component
public final class TenantExecutionLeases {
    private final JdbcTemplate jdbc;
    private final Semaphore slots;

    public TenantExecutionLeases(JdbcTemplate jdbc,
            @Value("${spring.datasource.hikari.maximum-pool-size:20}") int poolSize) {
        if (poolSize < 2) throw new IllegalArgumentException("Tenant execution requires a database pool of at least 2 connections");
        this.jdbc = jdbc;
        this.slots = new Semaphore(poolSize / 2);
    }

    public Lease acquire(Long tenantId) {
        if (tenantId == null) throw new BizException(403, "资源租户无效");
        if (!slots.tryAcquire()) throw new BizException(503, "执行并发已满，请稍后重试");
        Connection connection = null;
        try {
            if (TransactionSynchronizationManager.isActualTransactionActive()) {
                var rows = jdbc.queryForList("SELECT enabled FROM yc_tenant WHERE id = ? FOR SHARE", Boolean.class, tenantId);
                if (rows.isEmpty() || !rows.getFirst()) throw new BizException(403, "租户不存在或已停用");
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override public void afterCompletion(int status) { slots.release(); }
                });
                // The transaction, not the caller, owns this connection and lock.
                return new Lease(null, null);
            }
            connection = jdbc.getDataSource().getConnection();
            connection.setAutoCommit(false);
            try (var statement = connection.prepareStatement("SELECT enabled FROM yc_tenant WHERE id = ? FOR SHARE")) {
                statement.setLong(1, tenantId);
                try (var rows = statement.executeQuery()) {
                    if (!rows.next() || !rows.getBoolean(1)) throw new BizException(403, "租户不存在或已停用");
                }
            }
            return new Lease(connection, slots);
        } catch (SQLException | RuntimeException failure) {
            try { if (connection != null) closeConnection(connection); }
            catch (RuntimeException cleanup) { failure.addSuppressed(cleanup); }
            finally { slots.release(); }
            if (failure instanceof BizException denied) throw denied;
            throw new BizException(503, "暂时无法锁定执行租户，请重试");
        }
    }

    public static final class Lease implements AutoCloseable {
        private final Connection connection;
        private final Semaphore slots;
        private final AtomicBoolean closed = new AtomicBoolean();
        private Lease(Connection connection, Semaphore slots) { this.connection = connection; this.slots = slots; }

        @Override public void close() {
            if (connection == null || !closed.compareAndSet(false, true)) return;
            try { closeConnection(connection); }
            finally { slots.release(); }
        }
    }

    private static void closeConnection(Connection connection) {
        try {
            try { connection.rollback(); }
            finally { connection.close(); }
        } catch (SQLException failure) { throw new IllegalStateException("Unable to release tenant execution lock", failure); }
    }
}
