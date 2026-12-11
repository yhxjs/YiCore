/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.dataaccess;

import com.yicore.common.exception.BizException;
import java.util.Map;
import java.util.Set;

final class ConnectorValues {
    private ConnectorValues() { }
    static void keys(Map<String, Object> values, String... allowed) {
        if (values == null || !Set.of(allowed).containsAll(values.keySet())) throw invalid("包含不支持的配置字段");
    }
    static String text(Map<String, Object> values, String key) {
        Object value = values.get(key);
        if (!(value instanceof String text) || text.isBlank()) throw invalid("请填写 " + key); return text;
    }
    static int limit(Map<String, Object> values, String key, int defaultValue, int min, int max) {
        Object raw = values.getOrDefault(key, defaultValue);
        if (!(raw instanceof Number number) || number.doubleValue() != number.intValue() || number.intValue() < min || number.intValue() > max) throw invalid(key + " 超出允许范围");
        return number.intValue();
    }
    @SuppressWarnings("unchecked") static Map<String, Object> object(Object value) {
        if (!(value instanceof Map<?, ?> map) || map.keySet().stream().anyMatch(k -> !(k instanceof String))) throw invalid("需要对象配置");
        return (Map<String, Object>) map;
    }
    static BizException invalid(String message) { return new BizException(400, message); }
}
