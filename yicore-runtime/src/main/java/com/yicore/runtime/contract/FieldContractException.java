/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.contract;

import java.util.List;

/** Only paths and error codes are exposed; rejected values may contain secrets. */
public final class FieldContractException extends IllegalArgumentException {
    public record Violation(String path, String code) { }
    private final List<Violation> violations;

    public FieldContractException(List<Violation> violations) {
        super("Field contract rejected: " + violations);
        this.violations = List.copyOf(violations);
    }

    public List<Violation> violations() { return violations; }
}
