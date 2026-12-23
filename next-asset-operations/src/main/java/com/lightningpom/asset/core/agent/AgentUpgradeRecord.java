package com.lightningpom.asset.core.agent;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.Objects;

/** One upgrade attempt. The package bytes and signature are never stored here. */
public record AgentUpgradeRecord(
        TenantId tenant,
        String id,
        AgentId agentId,
        String packageName,
        String fromVersion,
        String toVersion,
        String packageSha256,
        AgentUpgradeStatus status,
        String detail,
        String leaseOwner,
        Instant leaseExpiresAt,
        String createdBy,
        Instant createdAt,
        Instant updatedAt) {

    public static final int MAX_DETAIL_CHARS = 512;

    public AgentUpgradeRecord {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(agentId, "agentId");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
        if (id == null || id.isBlank() || id.length() > 64) {
            throw new IllegalArgumentException("upgrade id is required and bounded");
        }
        if (detail != null && detail.length() > MAX_DETAIL_CHARS) {
            throw new IllegalArgumentException("detail is too long");
        }
        detail = detail == null ? "" : detail;
    }

    public AgentUpgradeRecord withStatus(AgentUpgradeStatus next, String reason, Instant now) {
        return new AgentUpgradeRecord(
                tenant,
                id,
                agentId,
                packageName,
                fromVersion,
                toVersion,
                packageSha256,
                next,
                reason,
                leaseOwner,
                leaseExpiresAt,
                createdBy,
                createdAt,
                now);
    }
}
