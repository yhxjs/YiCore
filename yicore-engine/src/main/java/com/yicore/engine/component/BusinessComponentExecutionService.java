/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.component;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.exception.BizException;
import com.yicore.engine.security.ResourceAccessService;
import com.yicore.runtime.compile.CompileException;
import com.yicore.runtime.compile.RuntimeCompiler;
import com.yicore.runtime.contract.FieldContractException;
import com.yicore.runtime.execute.ChainRuntime;
import com.yicore.runtime.execute.ExecutionOptions;
import com.yicore.runtime.execute.ExecutionStatus;
import com.yicore.runtime.ir.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static com.yicore.engine.component.BusinessComponentModels.*;

/** Only public inputs and projected outputs cross this API; no private graph or trace is serialized. */
@Service
public class BusinessComponentExecutionService {
    private final ResourceAccessService access;
    private final ComponentArtifactRepository components;
    private final RuntimeCompiler compiler;
    private final ObjectProvider<ChainRuntime> runtime;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final ComponentExecutionAudit audit;
    private com.yicore.engine.runtime.registry.ReleaseDependencies releases;
    @org.springframework.beans.factory.annotation.Autowired
    public void setReleases(com.yicore.engine.runtime.registry.ReleaseDependencies releases) { this.releases = releases; }

    public BusinessComponentExecutionService(ResourceAccessService access, ComponentArtifactRepository components,
            RuntimeCompiler compiler, ObjectProvider<ChainRuntime> runtime, JdbcTemplate jdbc, ObjectMapper json,
            ComponentExecutionAudit audit) {
        this.access = access; this.components = components; this.compiler = compiler;
        this.runtime = runtime; this.jdbc = jdbc; this.json = json;
        this.audit = audit;
    }

    public ExecutionView execute(long id, int version, ExecuteRequest request) {
        try (var tenantLease = access.holdTenant(ResourceAccessService.Type.COMPONENT, id)) {
            access.require(ResourceAccessService.Type.COMPONENT, id, "component:use");
            if (version <= 0) throw new BizException(400, "请选择固定组件版本");
            var codes = jdbc.queryForList("SELECT component_code FROM yc_component WHERE id = ? AND del_flag = '0' AND enabled = 1", String.class, id);
            if (codes.isEmpty()) throw new BizException(403, "组件不存在或没有访问权限");
            String code = codes.getFirst();
            var component = components.resolve(code, Integer.toString(version));
            if (component == null) throw new BizException(400, "组件版本不可用");
            String executionId = UUID.randomUUID().toString();
            Map<String, Object> input;
            try {
                @SuppressWarnings("unchecked") var normalized = (Map<String, Object>) component.contract().input().normalizeInput(request.input());
                input = normalized;
            } catch (FieldContractException failure) {
                return new ExecutionView(executionId, false, 0, Map.of(), "YC-COMPONENT-INPUT", "请检查输入字段",
                        failure.violations().stream().map(v -> new FieldError(v.path(), v.code())).toList());
            }
            var engine = runtime.getIfAvailable();
            if (engine == null) throw new BizException(503, "运行引擎尚未启用");
            Map<String, String> bindings = new LinkedHashMap<>();
            component.contract().input().propertyNames().forEach(name -> bindings.put(name, "input." + name));
            var call = json.convertValue(Map.of("id", "component-call", "type", "COMPONENT_REF",
                    "componentRef", Map.of("code", code, "version", Integer.toString(version)), "inputMap", bindings,
                    "outputMap", Map.of("output", "output.result")), NodeDefinition.class);
            var limits = new ExecutionLimits(30_000, 1_000, 16, 32, 10_000, 2 * 1024 * 1024);
            var document = new IrDocument("1.1", new ChainDefinition("public-component-call", "组件调用", "1", call, List.of()), limits, UiMetadata.empty());
            try {
                var compiled = compiler.compile(document);
                long tenant = access.tenantId(ResourceAccessService.Type.COMPONENT, id);
                releases.requireComponentDependencies(compiled, tenant);
                try (var ticket = audit.begin(executionId, id, version, tenant)) {
                    var result = engine.execute(compiled, input, ExecutionOptions.defaults().withExecutionId(executionId));
                    boolean success = result.status() == ExecutionStatus.SUCCEEDED;
                    @SuppressWarnings("unchecked") Map<String, Object> output = success ? (Map<String, Object>) result.output().get("result") : Map.of();
                    var view = new ExecutionView(executionId, success, result.durationMs(), output,
                            success ? null : result.error() == null ? "YC-COMPONENT-FAILED" : result.error().code(),
                            success ? "执行成功" : "组件执行失败，可凭执行标识联系组件维护者", List.of());
                    audit.complete(ticket, success, result.durationMs());
                    return view;
                }
            } catch (CompileException failure) {
                throw new BizException(400, "组件版本或依赖不可用，请联系组件维护者");
            }
        }
    }
}
