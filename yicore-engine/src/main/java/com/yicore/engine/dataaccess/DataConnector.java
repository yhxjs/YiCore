/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.dataaccess;

import java.util.Map;
import static com.yicore.engine.dataaccess.DataAccessModels.*;

/** Engine adapter SPI; execution Runtime remains independent of pools, databases, and HTTP. */
public interface DataConnector {
    ConnectorDescriptor descriptor();
    Map<String, Object> validateConnection(Map<String, Object> submitted, Map<String, Object> existing);
    Map<String, Object> publicConnection(Map<String, Object> config);
    boolean hasCredentials(Map<String, Object> config);
    void validateOperation(Map<String, Object> definition);
    Object fetch(ConnectionSnapshot connection, Map<String, Object> definition, Map<String, Object> parameters, long timeoutMillis);
    void test(ConnectionSnapshot connection);
}
