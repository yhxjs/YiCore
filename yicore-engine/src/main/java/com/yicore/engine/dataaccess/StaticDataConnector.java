/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.dataaccess;

import com.yicore.runtime.value.PlainJsonValues;
import org.springframework.stereotype.Component;
import java.util.List;
import java.util.Map;
import static com.yicore.engine.dataaccess.DataAccessModels.*;
import static com.yicore.engine.dataaccess.ConnectorValues.*;

@Component
public final class StaticDataConnector implements DataConnector {
    @Override public ConnectorDescriptor descriptor() { return new ConnectorDescriptor(ConnectorType.STATIC, "静态 JSON", false, List.of("版本化参考数据", "无需外部连接")); }
    @Override public Map<String, Object> validateConnection(Map<String, Object> submitted, Map<String, Object> existing) { throw invalid("静态数据不需要连接"); }
    @Override public Map<String, Object> publicConnection(Map<String, Object> config) { return Map.of(); }
    @Override public boolean hasCredentials(Map<String, Object> config) { return false; }
    @Override public void validateOperation(Map<String, Object> definition) { keys(definition, "data"); if (!definition.containsKey("data")) throw invalid("请提供静态数据"); PlainJsonValues.immutableCopy(definition.get("data")); }
    @Override public Object fetch(ConnectionSnapshot connection, Map<String, Object> definition, Map<String, Object> parameters, long timeoutMillis) { return PlainJsonValues.mutableCopy(definition.get("data")); }
    @Override public void test(ConnectionSnapshot connection) { }
}
