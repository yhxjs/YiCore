/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.examples.sms;

import com.yicore.api.action.ActionMethod;
import com.yicore.api.action.ActionParam;
import com.yicore.api.action.ActionSubject;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@ActionSubject(code = "demo_sms", name = "演示短信网关", type = "NOTIFY", desc = "独立应用，模拟发送短信与查询回执")
public class SmsActions {
    private final String instance;
    private final Map<String, Map<String, Object>> receipts = new LinkedHashMap<>() {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Map<String, Object>> eldest) { return size() > 1000; }
    };

    public SmsActions(String instance) { this.instance = instance; }

    @ActionMethod(code = "send", name = "发送短信", desc = "模拟发送，返回消息编号和回执")
    public synchronized Map<String, Object> send(
            @ActionParam(name = "phone", label = "手机号", required = true) String phone,
            @ActionParam(name = "template", label = "模板", enumOptions = {"LOGIN", "ORDER"}) String template,
            @ActionParam(name = "content", label = "内容") String content) {
        if (phone == null || phone.isBlank()) throw new IllegalArgumentException("手机号不能为空");
        if (template != null && !Set.of("LOGIN", "ORDER").contains(template)) throw new IllegalArgumentException("模板无效");
        String id = "demo-" + UUID.randomUUID();
        Map<String, Object> receipt = Map.of("msgId", id, "phone", phone, "template", template == null ? "" : template,
                "status", "SIMULATED", "demo", true, "instance", instance);
        receipts.put(id, receipt);
        return receipt;
    }

    @ActionMethod(code = "status", name = "查询短信状态", desc = "查询本实例最近 1000 条模拟回执，重启后清空")
    public synchronized Map<String, Object> status(
            @ActionParam(name = "messageId", label = "消息编号", required = true) String messageId) {
        if (messageId == null || messageId.isBlank()) throw new IllegalArgumentException("消息编号不能为空");
        return receipts.getOrDefault(messageId, Map.of("msgId", messageId, "status", "NOT_FOUND", "demo", true, "instance", instance));
    }
}
