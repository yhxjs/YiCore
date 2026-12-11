/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.dataaccess;

import jakarta.validation.constraints.*;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class DataAccessModels {
    private DataAccessModels() { }
    public enum ConnectorType { HTTP, MYSQL, STATIC }
    public record ConnectionRequest(@NotBlank @Size(max = 128) String name, @NotNull ConnectorType type,
            @NotBlank @Size(max = 64) String environment, @NotNull Map<String, Object> config, Long revision, boolean enabled) { }
    /** Secrets never return from the management API; omitted secret fields retain their stored values. */
    public record ConnectionView(String id, String name, ConnectorType type, String environment, Map<String, Object> config,
            boolean hasCredentials, long revision, boolean enabled, Set<String> permissions) { }
    public record EnvironmentConnectionMapping(String environmentCode, String sourceConnectionId, String targetConnectionId) { }
    public record EnvironmentConnectionTarget(String id, String name, ConnectorType type, boolean enabled) { }
    public record OperationRequest(@NotBlank @Pattern(regexp = "[A-Za-z][A-Za-z0-9_-]{0,127}") String code,
            @NotBlank @Size(max = 128) String name, @Size(max = 1000) String description, @NotNull ConnectorType type,
            String connectionId, @NotNull Map<String, Object> definition, @NotNull Map<String, Object> inputSchema,
            @NotNull Map<String, Object> outputSchema, Long revision) { }
    public record OperationDraft(String id, OperationRequest draft, long revision, Integer publishedVersion, Set<String> permissions) { }
    public record OperationContract(String id, String code, String name, String description, ConnectorType type, int version,
            String definitionHash, Map<String, Object> inputSchema, Map<String, Object> outputSchema, Set<String> permissions) { }
    public record RevisionRequest(@Positive long revision) { }
    public record PreviewRequest(@NotNull Map<String, Object> input, boolean live, Object sample) { }
    public record PreviewResult(boolean success, Object output, Map<String, Object> inferredSchema, long durationMs, Long connectionRevision, String message) { }
    public record ConnectorDescriptor(ConnectorType type, String name, boolean connectionRequired, List<String> features) { }
}
