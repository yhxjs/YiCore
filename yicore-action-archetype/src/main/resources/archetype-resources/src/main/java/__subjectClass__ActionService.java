/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package ${package};

import com.yicore.api.action.ActionMethod;
import com.yicore.api.action.ActionParam;
import com.yicore.api.action.ActionSubject;

import java.util.Map;

/**
 * ${subjectName} — archetype 生成的示例执行主体。
 * 由独立业务应用的 GatewayClient 注册并提供 HTTP RPC 调用。
 */
@ActionSubject(
        code = "${subjectCode}",
        name = "${subjectName}",
        type = "${subjectType}",
        desc = "archetype 生成，可按业务改写")
public class ${subjectClass}ActionService {

    @ActionMethod(code = "ping", name = "探活", desc = "示例动作，返回 echo")
    public Map<String, Object> ping(
            @ActionParam(name = "message", label = "消息", required = false, defaultValue = "ok") String message) {
        return Map.of(
                "subject", "${subjectCode}",
                "message", message == null ? "" : message);
    }
}
