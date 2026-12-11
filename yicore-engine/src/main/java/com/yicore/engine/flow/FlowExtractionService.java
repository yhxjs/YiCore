/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import com.yicore.common.exception.BizException;
import com.yicore.engine.component.BusinessComponentModels;
import com.yicore.engine.component.BusinessComponentService;
import com.yicore.engine.security.ResourceAccessService;
import jakarta.validation.constraints.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

@Service
public class FlowExtractionService {
    private final FlowDraftService drafts;
    private final FlowFragmentPlanner planner;
    private final BusinessComponentService components;
    private final FlowDocumentCompiler compiler;
    private final ResourceAccessService access;
    private final JdbcTemplate jdbc;
    private final com.yicore.runtime.compile.RuntimeCompiler runtime;
    private final com.yicore.engine.runtime.registry.ReleaseDependencies releases;
    private final com.yicore.engine.validate.IrReferenceValidationService references;
    private final org.springframework.transaction.support.TransactionTemplate creationTransaction;
    public FlowExtractionService(FlowDraftService drafts, FlowFragmentPlanner planner, BusinessComponentService components,
            FlowDocumentCompiler compiler, ResourceAccessService access, JdbcTemplate jdbc,
            com.yicore.runtime.compile.RuntimeCompiler runtime, com.yicore.engine.runtime.registry.ReleaseDependencies releases,
            org.springframework.transaction.PlatformTransactionManager transactions, com.yicore.engine.validate.IrReferenceValidationService references) {
        this.drafts = drafts; this.planner = planner; this.components = components; this.compiler = compiler; this.access = access; this.jdbc = jdbc;
        this.runtime = runtime; this.releases = releases;
        this.references = references;
        creationTransaction = new org.springframework.transaction.support.TransactionTemplate(transactions);
        creationTransaction.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
    }
    public record Request(@Positive long revision, @NotBlank String documentHash, @NotEmpty @Size(max = 198) Set<String> nodeIds,
            @NotNull Map<String, String> inputNames, @NotNull Map<String, String> outputNames,
            @NotBlank @Pattern(regexp = "[A-Za-z][A-Za-z0-9_-]{0,127}") String code, @NotBlank @Size(max = 128) String name,
            @Size(max = 1000) String description, @Size(max = 64) String category) { }
    public record Result(String componentId, int version, long revision, String callNodeId) { }
    public FlowFragmentPlanner.View check(long id, Request request) {
        var draft = checkDraft(id, request);
        return planner.plan(draft.document(), request.nodeIds(), request.inputNames(), request.outputNames(), request.code(), request.name(), draft.code()).view();
    }
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NEVER)
    public Result extract(long id, Request request) {
        var original = checkDraft(id, request);
        for (String permission : List.of("component:publish", "component:use", "component:read", "component:implementation:read")) access.requireOperation(permission);
        var plan = planner.plan(original.document(), request.nodeIds(), request.inputNames(), request.outputNames(), request.code(), request.name(), original.code());
        long tenant = access.tenantId(ResourceAccessService.Type.FLOW, id);
        return creationTransaction.execute(status -> {
            // 原流程保存成功前，新组件仅对当前提取事务可见。
            var preparation = access.prepareUnpublishedComponent(() -> {
                var published = components.createPublishedInTenant(new BusinessComponentModels.DraftRequest(request.code(), request.name(), request.description(), request.category(),
                        plan.implementation(), null), tenant);
                var replacement = compiler.compile(plan.replacement(), original.code(), original.name(), 1);
                return new Prepared(published.componentId(), published.version(), replacement, runtime.compile(replacement.ir()));
            });
            try (var identity = access.lockPublicationAuthorization()) {
                preparation.recordOwner();
                var prepared = preparation.value();
                checkDraft(id, request);
                long createdId = Long.parseLong(prepared.componentId());
                access.sameTenant(ResourceAccessService.Type.FLOW, id, ResourceAccessService.Type.COMPONENT, createdId);
                for (String permission : List.of("component:edit", "component:publish", "component:use", "component:read", "component:implementation:read"))
                    access.require(ResourceAccessService.Type.COMPONENT, createdId, permission);
                releases.lockForPublication(prepared.compiled());
                var implementation = com.yicore.runtime.ir.IrCodec.shared().decode(jdbc.queryForObject(
                        "SELECT ir_json FROM yc_chain_version WHERE chain_id = ? AND version_no = 1", String.class, createdId));
                access.requireDraft(implementation.chain().root());
                access.requireTenantReferences(tenant, implementation.chain().root());
                access.requireDraft(prepared.replacement().ir().chain().root());
                releases.requireDraftDependencies(prepared.compiled(), tenant);
                references.requirePublicationReferences(implementation);
                references.requirePublicationReferences(prepared.replacement().ir());
                long revision = drafts.save(id, new FlowModels.SaveRequest(original.name(), original.revision(), plan.replacement()));
                return new Result(prepared.componentId(), prepared.version(), revision, plan.callNodeId());
            }
        });
    }
    private record Prepared(String componentId, int version, FlowDocumentCompiler.Compilation replacement,
                            com.yicore.runtime.compile.CompiledChain compiled) { }
    private FlowModels.Draft checkDraft(long id, Request request) {
        access.require(ResourceAccessService.Type.FLOW, id, "flow:edit"); access.requireOperation("component:edit");
        var draft = drafts.get(id);
        if (request.revision() != draft.revision() || !Objects.equals(request.documentHash(), draft.documentHash())) throw new BizException(409, "流程已变化，请保存后重新检查选区");
        return draft;
    }
}
