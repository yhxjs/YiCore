/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.controller;

import com.yicore.common.security.RequirePermission;

import com.yicore.common.web.R;
import com.yicore.engine.authoring.ExecutionLimitsPolicy;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/engine/authoring")
@RequirePermission("flow:read")
public class ExecutionLimitsPolicyController {

    @GetMapping("/limits-policy")
    public R<ExecutionLimitsPolicy> policy() {
        return R.ok(ExecutionLimitsPolicy.canonical());
    }
}
