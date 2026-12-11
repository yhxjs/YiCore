/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import com.yicore.common.security.RequirePermission;
import com.yicore.common.web.PageResult;
import com.yicore.common.web.R;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import static com.yicore.engine.flow.FlowModels.*;

@RestController
@RequestMapping("/api/engine/flows")
public class FlowController {
    private final FlowDraftService service;
    private final FlowPreviewService preview;
    private final FlowExtractionService extraction;
    private final FlowDeploymentService deployments;
    public FlowController(FlowDraftService service, FlowPreviewService preview, FlowExtractionService extraction,
            FlowDeploymentService deployments) { this.service = service; this.preview = preview; this.extraction = extraction; this.deployments = deployments; }
    @GetMapping @RequirePermission("flow:read")
    public R<PageResult<Summary>> list(@RequestParam(name = "keyword", defaultValue = "") String keyword,
            @RequestParam(name = "current", defaultValue = "1") int current) { return R.ok(service.list(keyword, current)); }
    @GetMapping("/{id}") @RequirePermission("flow:read")
    public R<Draft> get(@PathVariable("id") long id) { return R.ok(service.get(id)); }
    @PostMapping @RequirePermission("flow:create")
    public R<String> create(@Valid @RequestBody SaveRequest request) { return R.ok(service.create(request)); }
    @PutMapping("/{id}") @RequirePermission("flow:edit")
    public R<Long> save(@PathVariable("id") long id, @Valid @RequestBody SaveRequest request) { return R.ok(service.save(id, request)); }
    @PostMapping("/{id}/preview") @RequirePermission("flow:debug")
    public R<PreviewResult> preview(@PathVariable("id") long id, @Valid @RequestBody PreviewRequest request) { return R.ok(preview.preview(id, request)); }
    @PostMapping("/{id}/extraction/check") @RequirePermission("flow:edit")
    public R<FlowFragmentPlanner.View> extractionCheck(@PathVariable("id") long id, @Valid @RequestBody FlowExtractionService.Request request) { return R.ok(extraction.check(id, request)); }
    @PostMapping("/{id}/extraction") @RequirePermission("flow:edit")
    public R<FlowExtractionService.Result> extract(@PathVariable("id") long id, @Valid @RequestBody FlowExtractionService.Request request) { return R.ok(extraction.extract(id, request)); }
    @PostMapping("/{id}/validate") @RequirePermission("flow:validate")
    public R<Validation> validate(@PathVariable("id") long id, @Valid @RequestBody RevisionRequest request) { return R.ok(service.validate(id, request.revision())); }
    @PostMapping("/{id}/publish") @RequirePermission("flow:publish")
    public R<Void> publish(@PathVariable("id") long id, @Valid @RequestBody PublishRequest request) { service.publish(id, request); return R.ok(); }
    @GetMapping("/{id}/versions") @RequirePermission("flow:read")
    public R<List<Version>> versions(@PathVariable("id") long id) { return R.ok(service.versions(id)); }
    @GetMapping("/{id}/versions/{baseVersion}/diff/{targetVersion}") @RequirePermission("flow:read")
    public R<FlowVersionDiff.Result> diff(@PathVariable("id") long id, @PathVariable("baseVersion") int baseVersion,
            @PathVariable("targetVersion") int targetVersion) { return R.ok(service.diff(id, baseVersion, targetVersion)); }
    @GetMapping("/{id}/published-contract") @RequirePermission("flow:read")
    public R<PublishedContract> publishedContract(@PathVariable("id") long id) { return R.ok(service.publishedContract(id)); }
    @PostMapping("/{id}/versions/{version}/restore") @RequirePermission("flow:edit")
    public R<Long> restore(@PathVariable("id") long id, @PathVariable("version") int version, @Valid @RequestBody RevisionRequest request) {
        return R.ok(service.restore(id, version, request.revision()));
    }

    @GetMapping("/{id}/deployments") @RequirePermission("flow:read")
    public R<List<FlowDeploymentService.Environment>> deployments(@PathVariable("id") long id) {
        return R.ok(deployments.deployments(id));
    }

    @GetMapping("/{id}/deployments/history") @RequirePermission("flow:read")
    public R<List<FlowDeploymentService.History>> deploymentHistory(@PathVariable("id") long id,
            @RequestParam("environment") String environment) {
        return R.ok(deployments.history(id, environment));
    }

    @GetMapping("/{id}/release-packages/{packageHash}") @RequirePermission("flow:read")
    public R<FlowReleasePackageService.ReleasePackage> releasePackage(@PathVariable("id") long id,
            @PathVariable("packageHash") String packageHash) {
        return R.ok(deployments.releasePackage(id, packageHash));
    }

    @PostMapping("/{id}/deployments/promote") @RequirePermission("flow:deploy")
    public R<Void> promote(@PathVariable("id") long id, @Valid @RequestBody PromotionRequest request) {
        deployments.promote(id, request.toServiceRequest());
        return R.ok();
    }

    @PostMapping("/{id}/deployments/rollback") @RequirePermission("flow:deploy")
    public R<Void> rollback(@PathVariable("id") long id, @Valid @RequestBody RollbackRequest request) {
        deployments.rollback(id, request.toServiceRequest());
        return R.ok();
    }

    public record PromotionRequest(String sourceEnvironment, String targetEnvironment, String packageHash,
            long expectedTargetRevision) {
        FlowDeploymentService.PromotionRequest toServiceRequest() {
            return new FlowDeploymentService.PromotionRequest(sourceEnvironment, targetEnvironment, packageHash,
                    expectedTargetRevision);
        }
    }

    public record RollbackRequest(String environmentCode, String historyId, long expectedTargetRevision) {
        FlowDeploymentService.RollbackRequest toServiceRequest() {
            return new FlowDeploymentService.RollbackRequest(environmentCode, historyId,
                    expectedTargetRevision);
        }
    }
}
