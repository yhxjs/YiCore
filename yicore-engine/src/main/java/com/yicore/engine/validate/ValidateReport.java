/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.validate;

import com.yicore.engine.web.JsonLongId;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

@Data
public class ValidateReport {
    private boolean passed;
    @JsonLongId
    private Long chainId;
    private String chainName;
    private Integer draftVersionNo;
    private String compiledHash;
    private String validatedAt;
    private String operator;
    private int issueCount;
    private List<ValidateIssue> issues = new ArrayList<>();
}
