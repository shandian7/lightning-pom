package com.lightningpom.ai.controlplane.api.groups;

import java.util.List;
import java.util.UUID;

public final class McpServerControllerViewGroups {

    private McpServerControllerViewGroups() {}

    public record McpServerViewIdentity(
            UUID id,
            String name,
            String description,
            String transport,
            String url,
            boolean enabled,
            int requestTimeoutMillis) {}

    public record McpServerViewAuth(boolean hasHeaders, List<String> headerNames) {}

    public record McpServerViewAudit(
            String createdBy, long createdAtEpochMillis, String updatedBy, long updatedAtEpochMillis) {}

    public record McpServerViewToolCounts(
            int totalToolCount, int approvedToolCount, int pendingToolCount, int missingToolCount) {}

    public record McpToolViewIdentity(UUID id, UUID serverId, String toolName, String description) {}

    public record McpToolViewSchema(
            Object inputSchema,
            Object definition,
            String definitionJson,
            String definitionSha256,
            Object annotations,
            boolean present) {}

    public record McpToolViewReview(
            String reviewStatus,
            String riskClass,
            String approvedDefinitionSha256,
            String approvedBy,
            Long approvedAtEpochMillis) {}

    public record McpToolViewTiming(long lastSeenAtEpochMillis, long createdAtEpochMillis, long updatedAtEpochMillis) {}
}
