/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import com.yicore.common.security.RequirePermission;
import com.yicore.common.web.R;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
@RequestMapping("/api/engine/flows/{id}/test-cases")
public class FlowRegressionController {
    private final FlowRegressionService service;
    private final FlowShadowExecutionService shadow;
    public FlowRegressionController(FlowRegressionService service, FlowShadowExecutionService shadow) {
        this.service = service; this.shadow = shadow;
    }
    public record Run(@Positive long revision, @NotBlank String documentHash) { }
    public record CompareVersions(@Positive int baselineVersion, @Positive int candidateVersion) { }
    public record ShadowRun(@Positive int candidateVersion,
            @NotBlank @Pattern(regexp = "development|test|production") String environmentCode) { }
    @GetMapping @RequirePermission("flow:read")
    public R<List<FlowRegressionService.Summary>> list(@PathVariable("id") long id) { return R.ok(service.list(id)); }
    @PostMapping @RequirePermission("flow:edit")
    public R<String> save(@PathVariable("id") long id, @Valid @RequestBody FlowRegressionService.Save request) { return R.ok(service.save(id, request)); }
    @DeleteMapping("/{caseId}") @RequirePermission("flow:edit")
    public R<Void> delete(@PathVariable("id") long id, @PathVariable("caseId") long caseId, @RequestParam("revision") long revision) { service.delete(id, caseId, revision); return R.ok(); }
    @PostMapping("/run") @RequirePermission("flow:debug")
    public R<FlowRegressionService.Report> run(@PathVariable("id") long id, @Valid @RequestBody Run request) { return R.ok(service.run(id, request.revision(), request.documentHash())); }
    @PostMapping("/compare-versions") @RequirePermission("flow:debug")
    public R<FlowRegressionService.VersionComparison> compareVersions(@PathVariable("id") long id,
            @Valid @RequestBody CompareVersions request) {
        return R.ok(service.compareVersions(id, request.baselineVersion(), request.candidateVersion()));
    }
    @PostMapping("/shadow-run") @RequirePermission("flow:debug")
    public R<FlowShadowExecutionService.ShadowReport> shadowRun(@PathVariable("id") long id,
            @Valid @RequestBody ShadowRun request) {
        return R.ok(shadow.run(id, request.candidateVersion(), request.environmentCode()));
    }
}
