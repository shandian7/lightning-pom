package com.lightningpom.ai.core.mcp;

import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.UUID;

/**
 * A discovered remote tool plus the exact definition that was reviewed.
 *
 * <p>The 18 flat components are grouped into identity, definition, review and timing; old accessors delegate.
 */
@SuppressWarnings("PMD.ExcessiveParameterList")
public record McpServerTool(
        McpToolIdentity identity, McpToolDefinition definition, McpToolReview review, McpToolTiming timing) {

    public McpServerTool(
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
        this(
                new McpToolIdentity(tenant, serverId, id, name),
                new McpToolDefinition(
                        description, inputSchemaJson, definitionJson, definitionSha256, annotationsJson, present),
                new McpToolReview(reviewStatus, riskClass, approvedDefinitionSha256, approvedBy, approvedAt),
                new McpToolTiming(lastSeenAt, createdAt, updatedAt));
    }

    public boolean approvedAndCurrent() {
        return definition.present()
                && review.reviewStatus() == ReviewStatus.APPROVED
                && review.riskClass() == RiskClass.READ_ONLY
                && definition.definitionSha256().equals(review.approvedDefinitionSha256());
    }

    public TenantId tenant() {
        return identity.tenant();
    }

    public UUID serverId() {
        return identity.serverId();
    }

    public UUID id() {
        return identity.id();
    }

    public String name() {
        return identity.name();
    }

    public String description() {
        return definition.description();
    }

    public String inputSchemaJson() {
        return definition.inputSchemaJson();
    }

    public String definitionJson() {
        return definition.definitionJson();
    }

    public String definitionSha256() {
        return definition.definitionSha256();
    }

    public String annotationsJson() {
        return definition.annotationsJson();
    }

    public boolean present() {
        return definition.present();
    }

    public ReviewStatus reviewStatus() {
        return review.reviewStatus();
    }

    public RiskClass riskClass() {
        return review.riskClass();
    }

    public String approvedDefinitionSha256() {
        return review.approvedDefinitionSha256();
    }

    public String approvedBy() {
        return review.approvedBy();
    }

    public Instant approvedAt() {
        return review.approvedAt();
    }

    public Instant lastSeenAt() {
        return timing.lastSeenAt();
    }

    public Instant createdAt() {
        return timing.createdAt();
    }

    public Instant updatedAt() {
        return timing.updatedAt();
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
