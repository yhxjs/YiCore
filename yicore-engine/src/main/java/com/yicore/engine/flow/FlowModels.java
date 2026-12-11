/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import jakarta.validation.constraints.*;
import java.util.List;
import java.util.Set;
import java.util.Map;

public final class FlowModels {
    private FlowModels() { }
    public record SaveRequest(@NotBlank @Size(max = 128) String name, Long revision, @NotNull FlowDocument document) { }
    public record RevisionRequest(@Positive long revision) { }
    public record PublishRequest(@Positive long revision, @NotBlank String documentHash, @Positive int version, @NotBlank String compiledHash) { }
    public record Summary(String id, String code, String name, long revision, Integer publishedVersion, Set<String> permissions) { }
    public record Draft(String id, String code, String name, long revision, String documentHash, FlowDocument document,
            List<FlowDiagnostic> diagnostics, Validation validation, Integer publishedVersion, Set<String> permissions) { }
    public record Validation(long revision, String documentHash, Integer version, String compiledHash, boolean success, List<FlowDiagnostic> diagnostics) { }
    public record Version(int version, String name, long draftRevision, String documentHash, String compilerVersion, String compiledHash) { }
    public record PublishedContract(int version, Map<String, Object> inputSchema, Map<String, Object> outputSchema) { }
    public record PreviewRequest(@Positive long revision, @NotBlank String documentHash, @NotNull Map<String, Object> input,
            @NotNull @Size(max = 200) Map<String, Map<String, Object>> mocks) { }
    public record PreviewResult(String executionId, boolean success, long durationMs, Object output, List<FlowDiagnostic> diagnostics,
            Map<String, String> nodeStates) { }
}
