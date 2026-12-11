/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.dataaccess;

import com.yicore.runtime.value.PlainJsonValues;
import java.util.Map;
import static com.yicore.engine.dataaccess.DataAccessModels.ConnectorType;

/** Internal only: neither JSON serialization nor exception text may expose connection credentials. */
public final class ConnectionSnapshot implements com.yicore.runtime.component.ExecutionResources.RevisionedResource {
    private final long id, revision;
    private final ConnectorType type;
    private final Map<String, Object> config;
    public ConnectionSnapshot(long id, long revision, ConnectorType type, Map<String, Object> config) {
        this.id = id; this.revision = revision; this.type = type; this.config = PlainJsonValues.immutableMapCopy(config);
    }
    public long id() { return id; }
    public long revision() { return revision; }
    public ConnectorType type() { return type; }
    @Override public com.yicore.runtime.component.ExecutionResources.ResourceRevision resourceRevision() {
        return new com.yicore.runtime.component.ExecutionResources.ResourceRevision("CONNECTION", id, revision);
    }
    Map<String, Object> config() { return config; }
    @Override public String toString() { return "ConnectionSnapshot[id=" + id + ", revision=" + revision + "]"; }
}
