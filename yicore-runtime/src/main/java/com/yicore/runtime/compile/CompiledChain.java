/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.compile;

import com.yicore.runtime.ir.ExecutionLimits;
import com.yicore.runtime.ir.VariableDefinition;
import com.yicore.runtime.value.PlainJsonValues;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Immutable compiled chain with stable registry identity. */
public record CompiledChain(
        String code,
        String name,
        String version,
        CompiledNode root,
        List<VariableDefinition> variables,
        ExecutionLimits limits,
        String semanticHash
) {
    public CompiledChain {
        code = keyPart(code, "code");
        version = keyPart(version, "version");
        variables = immutableVariables(variables);
        limits = Objects.requireNonNull(limits, "limits");
    }

    CompiledChain withSemanticHash(String hash) {
        return new CompiledChain(code, name, version, root, variables, limits, hash);
    }

    private static List<VariableDefinition> immutableVariables(List<VariableDefinition> variables) {
        if (variables == null || variables.isEmpty()) {
            return List.of();
        }
        List<VariableDefinition> copies = new ArrayList<>(variables.size());
        for (VariableDefinition variable : variables) {
            Objects.requireNonNull(variable, "variables must not contain null entries");
            copies.add(new VariableDefinition(
                    variable.path(),
                    variable.type(),
                    variable.direction(),
                    variable.required(),
                    PlainJsonValues.immutableCopy(variable.defaultValue()),
                    variable.mergePolicy(),
                    variable.customStrategy(),
                    variable.description()
            ));
        }
        return List.copyOf(copies);
    }

    private static String keyPart(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        if (value.indexOf('@') >= 0) {
            throw new IllegalArgumentException(name + " must not contain '@'");
        }
        return value;
    }
}
