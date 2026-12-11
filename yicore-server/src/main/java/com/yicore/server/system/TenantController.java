/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.system;

import com.yicore.common.security.RequirePermission;
import com.yicore.common.web.R;
import com.yicore.common.web.PageResult;
import com.yicore.engine.security.ResourceAccessService.Type;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import static com.yicore.server.system.TenantManagementService.*;

@RestController
@RequestMapping("/api/system/tenants")
@RequirePermission
public class TenantController {
    private final TenantManagementService service;
    public TenantController(TenantManagementService service) { this.service = service; }
    @GetMapping public R<List<Tenant>> list() { return R.ok(service.list()); }
    @PostMapping @RequirePermission("system:tenant:manage")
    public R<String> create(@Valid @RequestBody Save request) { return R.ok(service.save(null, request)); }
    @PutMapping("/{id}") @RequirePermission("system:tenant:manage")
    public R<Void> save(@PathVariable("id") long id, @Valid @RequestBody Save request) { service.save(id, request); return R.ok(); }
    @GetMapping("/resources") @RequirePermission("system:tenant:manage")
    public R<PageResult<Resource>> resources(@RequestParam("type") Type type, @RequestParam(value="tenantId", required=false) Long tenantId,
            @RequestParam(value="keyword", defaultValue="") String keyword, @RequestParam(value="current", defaultValue="1") int current) {
        return R.ok(service.resources(type, tenantId, keyword, current));
    }
    @PutMapping("/resources/{type}/{id}") @RequirePermission("system:tenant:manage")
    public R<Void> assign(@PathVariable("type") Type type, @PathVariable("id") long id, @Valid @RequestBody Assignment request) { service.assign(type, id, request); return R.ok(); }
}
