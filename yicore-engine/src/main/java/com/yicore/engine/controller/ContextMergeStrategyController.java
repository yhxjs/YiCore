/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.controller;

import com.yicore.common.security.RequirePermission;

import com.yicore.common.web.R;
import com.yicore.runtime.context.ContextMergeStrategyRegistry;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/engine/authoring")
@RequirePermission("flow:read")
public class ContextMergeStrategyController {

    private final ContextMergeStrategyRegistry registry;

    public ContextMergeStrategyController(ContextMergeStrategyRegistry registry) {
        this.registry = registry;
    }

    @GetMapping("/context-merge-strategies")
    public R<List<ContextMergeStrategyOption>> list() {
        return R.ok(registry.names().stream()
                .map(ContextMergeStrategyOption::new)
                .toList());
    }

    public record ContextMergeStrategyOption(String name) {
    }
}
