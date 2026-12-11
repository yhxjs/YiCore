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
@RequestMapping("/api/engine/connections")
public class ConnectionController {
    private final ConnectionService service;
    private final DataConnectorRegistry connectors;
    public ConnectionController(ConnectionService service, DataConnectorRegistry connectors) { this.service = service; this.connectors = connectors; }
    @GetMapping @RequirePermission("connection:read")
    public R<PageResult<ConnectionView>> list(@RequestParam(name = "keyword", defaultValue = "") String keyword,
            @RequestParam(name = "current", defaultValue = "1") int current) { return R.ok(service.list(keyword, current)); }
    @GetMapping("/types") @RequirePermission("datasource:read")
    public R<List<ConnectorDescriptor>> types() { return R.ok(connectors.descriptors()); }
    @GetMapping("/{id}") @RequirePermission("connection:read")
    public R<ConnectionView> get(@PathVariable("id") long id) { return R.ok(service.get(id)); }
    @PostMapping @RequirePermission("connection:manage")
    public R<String> create(@Valid @RequestBody ConnectionRequest request) { return R.ok(service.save(null, request)); }
    @PutMapping("/{id}") @RequirePermission("connection:manage")
    public R<String> update(@PathVariable("id") long id, @Valid @RequestBody ConnectionRequest request) { return R.ok(service.save(id, request)); }
    @GetMapping("/{id}/environment-mappings") @RequirePermission("connection:manage")
    public R<List<EnvironmentConnectionMapping>> environmentMappings(@PathVariable("id") long id) { return R.ok(service.environmentMappings(id)); }
    @GetMapping("/{id}/environment-targets") @RequirePermission("connection:manage")
    public R<List<EnvironmentConnectionTarget>> environmentTargets(@PathVariable("id") long id) { return R.ok(service.environmentTargets(id)); }
    @PutMapping("/{id}/environment-mappings") @RequirePermission("connection:manage")
    public R<Void> saveEnvironmentMapping(@PathVariable("id") long id, @Valid @RequestBody EnvironmentConnectionMapping request) {
        service.saveEnvironmentMapping(id, request); return R.ok();
    }
    @DeleteMapping("/{id}/environment-mappings/{environmentCode}") @RequirePermission("connection:manage")
    public R<Void> deleteEnvironmentMapping(@PathVariable("id") long id, @PathVariable("environmentCode") String environmentCode) {
        service.deleteEnvironmentMapping(id, environmentCode); return R.ok();
    }
    @PostMapping("/{id}/test") @RequirePermission("connection:test")
    public R<Boolean> test(@PathVariable("id") long id) { return R.ok(service.test(id)); }
}
