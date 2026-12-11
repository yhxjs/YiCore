/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.dataaccess;

import org.springframework.stereotype.Component;
import java.util.*;
import static com.yicore.engine.dataaccess.DataAccessModels.*;

@Component
public final class DataConnectorRegistry {
    private final Map<ConnectorType, DataConnector> connectors = new EnumMap<>(ConnectorType.class);
    public DataConnectorRegistry(List<DataConnector> connectors) {
        for (var connector : connectors) if (this.connectors.put(connector.descriptor().type(), connector) != null) throw new IllegalArgumentException("Duplicate connector");
    }
    public DataConnector require(ConnectorType type) {
        var connector = connectors.get(type); if (connector == null) throw ConnectorValues.invalid("连接类型不可用"); return connector;
    }
    public List<ConnectorDescriptor> descriptors() { return connectors.values().stream().map(DataConnector::descriptor).toList(); }
}
