package com.lightningpom.core.mcp;

import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.UUID;

/** A discovered remote tool plus the exact definition that was reviewed. */
public record McpServerTool(
        TenantId tenant,
        UUID serverId,
        UUID id,
        String name,
        String description,
        String inputSchemaJson,
        String definitionJson,
        String definitionSha256,
        String annotationsJson,
        boolean present,
        ReviewStatus reviewStatus,
        RiskClass riskClass,
        String approvedDefinitionSha256,
        String approvedBy,
        Instant approvedAt,
        Instant lastSeenAt,
        Instant createdAt,
        Instant updatedAt) {

    public boolean approvedAndCurrent() {
        return present
                && reviewStatus == ReviewStatus.APPROVED
                && riskClass == RiskClass.READ_ONLY
                && definitionSha256.equals(approvedDefinitionSha256);
    }

    public enum ReviewStatus {
        PENDING,
        APPROVED,
        BLOCKED
    }

    public enum RiskClass {
        READ_ONLY,
        WRITE
    }
}
