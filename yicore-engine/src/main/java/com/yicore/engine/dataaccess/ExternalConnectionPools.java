/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.dataaccess;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;
import javax.sql.DataSource;
import java.util.LinkedHashMap;
import java.util.Map;
import static com.yicore.engine.dataaccess.ConnectorValues.*;

/** Bounded pools use independent credentials and never borrow the application's DataSource. */
@Component
public final class ExternalConnectionPools {
    private final Map<String, Pool> pools = new LinkedHashMap<>(16, .75f, true);
    private boolean closed;
    private static final int MAX_POOLS = 16;
    public synchronized Lease acquire(ConnectionSnapshot connection) {
        if (closed) throw new IllegalStateException("Connection pools closed");
        String key = connection.id() + ":" + connection.revision();
        Pool pool = pools.get(key);
        if (pool == null) {
            // Superseded pools remain alive until their last in-flight borrower returns.
            var entries = pools.entrySet().iterator();
            while (entries.hasNext()) {
                var entry = entries.next();
                if (entry.getValue().borrowers == 0 && (entry.getKey().startsWith(connection.id() + ":") || pools.size() >= MAX_POOLS)) {
                    entry.getValue().source.close(); entries.remove();
                }
            }
            if (pools.size() >= MAX_POOLS) throw new IllegalStateException("External connection pool capacity reached");
            var config = connection.config();
            var hikari = new HikariConfig();
            hikari.setPoolName("yc-external-" + connection.id() + "-" + connection.revision());
            hikari.setJdbcUrl("jdbc:mysql://" + text(config, "host") + ":" + limit(config, "port", 3306, 1, 65535) + "/" + text(config, "database"));
            hikari.setUsername(text(config, "username")); hikari.setPassword(String.valueOf(config.getOrDefault("password", "")));
            hikari.setMaximumPoolSize(2); hikari.setMinimumIdle(0); hikari.setConnectionTimeout(1000); hikari.setValidationTimeout(1000);
            hikari.setIdleTimeout(60_000); hikari.setMaxLifetime(300_000); hikari.setInitializationFailTimeout(-1); hikari.setReadOnly(true);
            hikari.addDataSourceProperty("connectTimeout", "2000"); hikari.addDataSourceProperty("socketTimeout", "10000");
            hikari.addDataSourceProperty("sslMode", config.getOrDefault("sslMode", "VERIFY_IDENTITY"));
            hikari.addDataSourceProperty("allowMultiQueries", "false"); hikari.addDataSourceProperty("allowLoadLocalInfile", "false");
            hikari.addDataSourceProperty("allowUrlInLocalInfile", "false"); hikari.addDataSourceProperty("allowPublicKeyRetrieval", "false");
            hikari.addDataSourceProperty("autoDeserialize", "false"); hikari.addDataSourceProperty("serverTimezone", "UTC");
            pool = new Pool(new HikariDataSource(hikari)); pools.put(key, pool);
        }
        pool.borrowers++;
        return new Lease(pool);
    }
    public final class Lease implements AutoCloseable {
        private final Pool pool; private boolean released;
        private Lease(Pool pool) { this.pool = pool; }
        public DataSource source() { return pool.source; }
        @Override public void close() { synchronized (ExternalConnectionPools.this) { if (!released) { released = true; pool.borrowers--; } } }
    }
    private static final class Pool {
        final HikariDataSource source; int borrowers;
        Pool(HikariDataSource source) { this.source = source; }
    }
    @PreDestroy public synchronized void close() { closed = true; pools.values().forEach(p -> p.source.close()); pools.clear(); }
}
