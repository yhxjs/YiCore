/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.dataaccess;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.SQLException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/** Keep actionable failure signals without logging SQL, parameters, credentials or response bodies. */
final class DataAccessDiagnostics {
    private static final Logger LOG = LoggerFactory.getLogger(DataAccessDiagnostics.class);

    private DataAccessDiagnostics() { }

    static void warn(String action, long resourceId, Long connectionId, Long revision, String traceId, Throwable failure) {
        Throwable root = failure;
        SQLException sql = null;
        boolean timeout = false;
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable current = failure; current != null && seen.size() < 32 && seen.add(current); current = current.getCause()) {
            root = current;
            if (current instanceof SQLException value) sql = value;
            if (current instanceof java.sql.SQLTimeoutException || current instanceof java.net.SocketTimeoutException
                    || current instanceof java.util.concurrent.TimeoutException)
                timeout = true;
        }
        String state = sql == null ? null : sql.getSQLState();
        if (state != null && !state.matches("[A-Za-z0-9]{5}")) state = "<invalid>";
        String category = timeout ? "TIMEOUT"
                : state != null && state.startsWith("28") ? "AUTHENTICATION"
                : state != null && state.startsWith("08") ? "CONNECTION"
                : sql != null ? "SQL"
                : root instanceof IllegalArgumentException ? "CONTRACT"
                : root instanceof java.io.IOException ? "IO" : "EXECUTION";
        String safeTrace = traceId != null && traceId.matches("[A-Za-z0-9_.:-]{1,128}") ? traceId : "<invalid>";
        // Deliberately omit Throwable arguments and exception messages, including their cause chain.
        LOG.warn("data access failure action={} resourceId={} connectionId={} revision={} traceId={} category={} failureType={} rootType={} sqlState={} sqlErrorCode={}",
                action, resourceId, connectionId, revision, safeTrace, category, failure.getClass().getName(),
                root.getClass().getName(), state, sql == null ? null : sql.getErrorCode());
    }
}
