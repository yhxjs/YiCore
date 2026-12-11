/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.action;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.security.SecurityContext;
import com.yicore.common.security.TenantGuard;
import com.yicore.engine.gateway.GatewayService;
import org.springframework.stereotype.Component;
import java.util.Collection;
import java.util.LinkedHashMap;

/** 已授权业务应用通过 HTTP 注册的动作目录。 */
@Component
public class ActionRegistry {
    private final GatewayService gateways;
    private final ObjectMapper json;
    public ActionRegistry(GatewayService gateways, ObjectMapper json) { this.gateways = gateways; this.json = json; }

    public Collection<ActionSubjectMeta> listSubjects() { return gateways.catalog().stream().map(this::metadata).toList(); }
    public ActionSubjectMeta getSubject(String code) {
        var provider = gateways.byCode(code);
        if (provider == null || !provider.enabled()) return null;
        if (SecurityContext.get() != null) TenantGuard.require(provider.tenantId());
        return metadata(provider);
    }
    public ActionMethodMeta getAction(String subjectCode, String actionCode) {
        var subject = getSubject(subjectCode);
        return subject == null ? null : subject.getActions().get(actionCode);
    }
    private ActionSubjectMeta metadata(GatewayService.Provider p) {
        var subject = new ActionSubjectMeta();
        subject.setCode(p.code()); subject.setName(p.name()); subject.setDesc(p.description()); subject.setType("GATEWAY");
        var methods = new LinkedHashMap<String, ActionMethodMeta>();
        p.actions().forEach(action -> methods.put(action.code(), json.convertValue(action, ActionMethodMeta.class)));
        subject.setActions(methods);
        return subject;
    }
}
