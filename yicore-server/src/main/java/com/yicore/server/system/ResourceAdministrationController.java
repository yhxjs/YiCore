/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.system;

import com.yicore.common.security.RequirePermission;
import com.yicore.common.web.PageResult;
import com.yicore.common.web.R;
import com.yicore.engine.security.ResourceAccessService.Type;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import static com.yicore.server.system.SystemModels.*;

@RestController
@RequestMapping("/api/system")
@RequirePermission("system:resource:grant")
public class ResourceAdministrationController {
    private final ResourceGrantManagementService grants;
    private final AuditQueryService audit;
    public ResourceAdministrationController(ResourceGrantManagementService grants, AuditQueryService audit) {
        this.grants = grants; this.audit = audit;
    }

    @GetMapping("/roles/{roleId}/resource-grants")
    public R<List<ResourceGrantView>> grants(@PathVariable("roleId") long roleId) { return R.ok(grants.list(roleId)); }

    @PutMapping("/roles/{roleId}/resource-grants/{type}/{id}")
    public R<Void> save(@PathVariable("roleId") long roleId, @PathVariable("type") Type type,
                        @PathVariable("id") String id, @Valid @RequestBody ResourceGrantRequest request) {
        grants.save(roleId, type, id, request); return R.ok();
    }

    @GetMapping("/resources")
    public R<PageResult<ResourceView>> resources(@RequestParam("type") Type type,
                                                @RequestParam(name = "keyword", defaultValue = "") String keyword,
                                                @RequestParam(name = "current", defaultValue = "1") int current,
                                                @RequestParam(name = "tenantId", required = false) Long tenantId) {
        return R.ok(grants.candidates(type, keyword, current, tenantId));
    }

    @GetMapping("/audit")
    @RequirePermission("system:audit:read")
    public R<PageResult<AuditView>> audit(@RequestParam(name = "keyword", defaultValue = "") String keyword,
                                         @RequestParam(name = "current", defaultValue = "1") int current,
                                         @RequestParam(name = "size", defaultValue = "20") int size,
                                         @RequestParam(name = "from", required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE_TIME) java.time.Instant from,
                                         @RequestParam(name = "until", required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE_TIME) java.time.Instant until) {
        return R.ok(audit.list(keyword, current, size, from, until));
    }
}
