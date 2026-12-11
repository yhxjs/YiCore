/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.component;

import com.yicore.common.security.RequirePermission;
import com.yicore.common.web.R;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
@RequestMapping("/api/engine/business-components/{id}/lifecycle")
@RequirePermission("component:publish")
public class ComponentLifecycleController {
    private final ComponentLifecycleService service;
    public ComponentLifecycleController(ComponentLifecycleService service) { this.service = service; }
    @GetMapping public R<List<ComponentLifecycleService.State>> list(@PathVariable("id") long id) { return R.ok(service.list(id)); }
    @PutMapping("/{version}") public R<Void> change(@PathVariable("id") long id, @PathVariable("version") int version, @Valid @RequestBody ComponentLifecycleService.Change change) { service.change(id, version, change); return R.ok(); }
}
