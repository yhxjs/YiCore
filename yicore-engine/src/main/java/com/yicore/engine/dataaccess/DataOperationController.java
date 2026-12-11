/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.dataaccess;

import com.yicore.common.security.RequirePermission;
import com.yicore.common.web.PageResult;
import com.yicore.common.web.R;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import static com.yicore.engine.dataaccess.DataAccessModels.*;

@RestController
@RequestMapping("/api/engine/data-operations")
public class DataOperationController {
    private final DataOperationService service;
    public DataOperationController(DataOperationService service) { this.service = service; }
    @GetMapping @RequirePermission("datasource:read")
    public R<PageResult<OperationContract>> list(@RequestParam(name = "keyword", defaultValue = "") String keyword,
            @RequestParam(name = "current", defaultValue = "1") int current) { return R.ok(service.catalog(keyword, current)); }
    @GetMapping("/authoring") @RequirePermission("datasource:manage")
    public R<PageResult<OperationDraft>> drafts(@RequestParam(name = "keyword", defaultValue = "") String keyword,
            @RequestParam(name = "current", defaultValue = "1") int current) { return R.ok(service.drafts(keyword, current)); }
    @GetMapping("/{id}/authoring") @RequirePermission("datasource:manage")
    public R<OperationDraft> draft(@PathVariable("id") long id) { return R.ok(service.draft(id)); }
    @GetMapping("/contracts/{code}/{version}") @RequirePermission("datasource:read")
    public R<OperationContract> contract(@PathVariable("code") String code, @PathVariable("version") int version) { return R.ok(service.contract(code, version)); }
    @GetMapping("/{id}/versions") @RequirePermission("datasource:read")
    public R<List<OperationContract>> versions(@PathVariable("id") long id) { return R.ok(service.versions(id)); }
    @PostMapping @RequirePermission("datasource:manage")
    public R<String> create(@Valid @RequestBody OperationRequest request) { return R.ok(service.save(null, request)); }
    @PutMapping("/{id}") @RequirePermission("datasource:manage")
    public R<String> update(@PathVariable("id") long id, @Valid @RequestBody OperationRequest request) { return R.ok(service.save(id, request)); }
    @PostMapping("/{id}/publish") @RequirePermission("datasource:publish")
    public R<OperationContract> publish(@PathVariable("id") long id, @Valid @RequestBody RevisionRequest request) { return R.ok(service.publish(id, request.revision())); }
    @PostMapping("/{id}/preview") @RequirePermission("datasource:manage")
    public R<PreviewResult> preview(@PathVariable("id") long id, @Valid @RequestBody PreviewRequest request) { return R.ok(service.preview(id, request)); }
    @DeleteMapping("/{id}") @RequirePermission("datasource:manage")
    public R<Void> delete(@PathVariable("id") long id, @RequestParam("revision") long revision) { service.delete(id, revision); return R.ok(); }
}
