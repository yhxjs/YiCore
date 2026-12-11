/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.component;

import com.yicore.common.security.RequirePermission;
import com.yicore.common.web.PageResult;
import com.yicore.common.web.R;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import static com.yicore.engine.component.BusinessComponentModels.*;

@RestController
@RequestMapping("/api/engine/business-components")
public class BusinessComponentController {
    private final BusinessComponentService service;
    private final BusinessComponentExecutionService execution;
    public BusinessComponentController(BusinessComponentService service, BusinessComponentExecutionService execution) {
        this.service = service; this.execution = execution;
    }

    @GetMapping @RequirePermission("component:read")
    public R<PageResult<PublicView>> catalog(@RequestParam(defaultValue = "", name = "keyword") String keyword,
            @RequestParam(defaultValue = "1", name = "current") int current,
            @RequestParam(required = false, name = "category") String category) { return R.ok(service.catalog(keyword, category, current)); }

    @GetMapping("/{id}/versions") @RequirePermission("component:read")
    public R<List<PublicView>> versions(@PathVariable("id") long id) { return R.ok(service.versions(id)); }
    @GetMapping("/{id}/versions/{version}/references") @RequirePermission("component:implementation:read")
    public R<List<FlowReference>> references(@PathVariable("id") long id, @PathVariable("version") int version) {
        return R.ok(service.references(id, version));
    }
    @GetMapping("/contracts/{code}/{version}") @RequirePermission("component:read")
    public R<PublicView> contract(@PathVariable("code") String code, @PathVariable("version") int version) { return R.ok(service.contract(code, version)); }

    @GetMapping("/authoring") @RequirePermission("component:implementation:read")
    public R<PageResult<DraftView>> drafts(@RequestParam(defaultValue = "", name = "keyword") String keyword,
            @RequestParam(defaultValue = "1", name = "current") int current,
            @RequestParam(required = false, name = "category") String category) { return R.ok(service.drafts(keyword, category, current)); }

    @GetMapping("/{id}/authoring") @RequirePermission("component:implementation:read")
    public R<DraftView> draft(@PathVariable("id") long id) { return R.ok(service.draft(id)); }

    @PostMapping @RequirePermission("component:edit")
    public R<String> create(@Valid @RequestBody DraftRequest request) { return R.ok(service.save(null, request)); }

    @PutMapping("/{id}") @RequirePermission("component:edit")
    public R<String> save(@PathVariable("id") long id, @Valid @RequestBody DraftRequest request) { return R.ok(service.save(id, request)); }

    @PostMapping("/{id}/publish") @RequirePermission("component:publish")
    public R<Publication> publish(@PathVariable("id") long id, @Valid @RequestBody PublishRequest request) { return R.ok(service.publish(id, request)); }

    @PostMapping("/{id}/versions/{version}/execute") @RequirePermission("component:use")
    public R<ExecutionView> execute(@PathVariable("id") long id, @PathVariable("version") int version,
            @Valid @RequestBody ExecuteRequest request) { return R.ok(execution.execute(id, version, request)); }
}
