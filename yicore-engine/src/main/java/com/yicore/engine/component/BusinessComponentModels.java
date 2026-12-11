/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.component;

import jakarta.validation.constraints.*;
import com.yicore.engine.flow.FlowDocument;
import com.yicore.engine.flow.FlowModels;
import com.yicore.engine.flow.FlowDiagnostic;
import java.util.Map;
import java.util.Set;

public final class BusinessComponentModels {
    private BusinessComponentModels() { }
    public record DraftRequest(@NotBlank @Pattern(regexp = "[A-Za-z][A-Za-z0-9_-]{0,127}") String code,
            @NotBlank @Size(max = 128) String name, @Size(max = 1000) String description, @Size(max = 64) String category,
            @NotNull FlowDocument document, Long revision) { }

    /** This DTO is the only component version shape exposed to consumers. */
    public record PublicView(String id, String code, String name, String description, String category, int version,
            Map<String, Object> inputSchema, Map<String, Object> outputSchema, Set<String> permissions) { }
    public record RuleState(long revision, String documentHash, FlowModels.Validation validation,
            java.util.List<FlowDiagnostic> diagnostics, Integer publishedVersion) { }
    public record DraftView(String id, long revision, DraftRequest draft, Integer publishedVersion, Set<String> permissions, RuleState rules) { }
    public record PublishRequest(@Positive long revision, @NotBlank String implementationHash) { }
    public record Publication(String componentId, int version, long revision) { }
    public record ExecuteRequest(@NotNull Map<String, Object> input) { }
    public record ExecutionView(String executionId, boolean success, long durationMs,
            Map<String, Object> output, String errorCode, String message, java.util.List<FieldError> fields) { }
    public record FieldError(String path, String code) { }
    public record FlowReference(String flowCode, String flowName, Integer flowVersion, String source) { }
}
