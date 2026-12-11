/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.component;

import com.yicore.common.security.RequirePermission;
import com.yicore.common.web.R;
import com.yicore.engine.flow.*;
import com.yicore.engine.security.ResourceAccessService.Type;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
@RequestMapping("/api/engine/business-components/{id}/rules")
public class ComponentRuleController {
    private final BusinessComponentService components;
    private final FlowDraftService rules;
    private final FlowRegressionService regressions;
    public ComponentRuleController(BusinessComponentService components, FlowDraftService rules, FlowRegressionService regressions) {
        this.components = components; this.rules = rules; this.regressions = regressions;
    }
    @PostMapping("/validate") @RequirePermission("component:edit")
    public R<FlowModels.Validation> validate(@PathVariable("id") long id, @Valid @RequestBody FlowModels.RevisionRequest request) {
        return R.ok(components.validate(id, request.revision()));
    }
    @PostMapping("/preview") @RequirePermission("component:edit")
    public R<FlowModels.PreviewResult> preview(@PathVariable("id") long id, @Valid @RequestBody FlowModels.PreviewRequest request) {
        return R.ok(components.preview(id, request));
    }
    @GetMapping("/versions") @RequirePermission("component:implementation:read")
    public R<List<FlowModels.Version>> versions(@PathVariable("id") long id) { return R.ok(rules.componentVersions(id)); }
    @GetMapping("/versions/{baseVersion}/diff/{targetVersion}") @RequirePermission("component:implementation:read")
    public R<FlowVersionDiff.Result> diff(@PathVariable("id") long id, @PathVariable("baseVersion") int baseVersion,
            @PathVariable("targetVersion") int targetVersion) { return R.ok(rules.componentDiff(id, baseVersion, targetVersion)); }
    @PostMapping("/versions/{version}/restore") @RequirePermission("component:edit")
    public R<Long> restore(@PathVariable("id") long id, @PathVariable("version") int version, @Valid @RequestBody FlowModels.RevisionRequest request) {
        return R.ok(components.restore(id, version, request.revision()));
    }
    @GetMapping("/test-cases") @RequirePermission("component:implementation:read")
    public R<List<FlowRegressionService.Summary>> list(@PathVariable("id") long id) { return R.ok(regressions.list(Type.COMPONENT, id)); }
    @PostMapping("/test-cases") @RequirePermission("component:edit")
    public R<String> save(@PathVariable("id") long id, @Valid @RequestBody FlowRegressionService.Save request) {
        return R.ok(regressions.save(Type.COMPONENT, id, request));
    }
    @DeleteMapping("/test-cases/{caseId}") @RequirePermission("component:edit")
    public R<Void> delete(@PathVariable("id") long id, @PathVariable("caseId") long caseId, @RequestParam("revision") long revision) {
        regressions.delete(Type.COMPONENT, id, caseId, revision); return R.ok();
    }
    @PostMapping("/test-cases/run") @RequirePermission("component:edit")
    public R<FlowRegressionService.Report> run(@PathVariable("id") long id, @Valid @RequestBody FlowRegressionController.Run request) {
        return R.ok(regressions.run(Type.COMPONENT, id, request.revision(), request.documentHash()));
    }
    @PostMapping("/test-cases/compare-versions") @RequirePermission("component:implementation:read")
    public R<FlowRegressionService.VersionComparison> compareVersions(@PathVariable("id") long id,
            @Valid @RequestBody FlowRegressionController.CompareVersions request) {
        return R.ok(regressions.compareVersions(Type.COMPONENT, id, request.baselineVersion(), request.candidateVersion()));
    }
}
