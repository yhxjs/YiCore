/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.gateway;

import com.yicore.common.security.RequirePermission;
import com.yicore.common.web.R;
import com.yicore.common.web.PageResult;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/engine/gateway/providers")
@RequirePermission("interaction:read")
public class GatewayProviderController {
    private final GatewayService service;
    public GatewayProviderController(GatewayService service) { this.service = service; }
    @GetMapping public R<PageResult<GatewayService.ProviderView>> list(
            @RequestParam(name = "current", defaultValue = "1") int current, @RequestParam(name = "size", defaultValue = "10") int size) {
        return R.ok(service.list(current, size));
    }
    @PostMapping @RequirePermission("interaction:manage")
    public R<GatewayService.Credential> create(@RequestBody GatewayService.ProviderForm form) { return R.ok(service.create(form)); }
    @PutMapping("/{id}") @RequirePermission("interaction:manage")
    public R<Void> update(@PathVariable("id") long id, @RequestBody GatewayService.ProviderForm form) { service.update(id, form); return R.ok(); }
    @PostMapping("/{id}/rotate") @RequirePermission("interaction:manage")
    public R<GatewayService.Credential> rotate(@PathVariable("id") long id) { return R.ok(service.rotate(id)); }
}
