package com.lightningpom.core.pipeline;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Authoritative parent/child relationship for one cross-tenant sub-pipeline invocation. */
public record PipelineCrossTenantRunLink(
        UUID id,
        UUID parentTenantId,
        UUID parentRunId,
        UUID parentStageRunId,
        UUID parentDefinitionId,
        UUID childTenantId,
        UUID childRunId,
        UUID childDefinitionId,
        UUID grantId,
        String instanceKey,
        int callDepth,
        Mode mode,
        State state,
        int attempts,
        Instant nextAttemptAt,
        String claimToken,
        Instant claimExpiresAt,
        String lastError,
        Instant appliedAt,
        Instant createdAt,
        Instant updatedAt) {

    public PipelineCrossTenantRunLink {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(parentTenantId, "parentTenantId");
        Objects.requireNonNull(parentRunId, "parentRunId");
        Objects.requireNonNull(parentStageRunId, "parentStageRunId");
        Objects.requireNonNull(parentDefinitionId, "parentDefinitionId");
        Objects.requireNonNull(childTenantId, "childTenantId");
        Objects.requireNonNull(childRunId, "childRunId");
        Objects.requireNonNull(childDefinitionId, "childDefinitionId");
        Objects.requireNonNull(grantId, "grantId");
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(nextAttemptAt, "nextAttemptAt");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
        if (parentTenantId.equals(childTenantId)) {
            throw new IllegalArgumentException("a cross-tenant run link must span two tenants");
        }
        if (callDepth < 0 || callDepth > 8) {
            throw new IllegalArgumentException("sub-pipeline call depth must be between 0 and 8");
        }
        if (attempts < 0) {
            throw new IllegalArgumentException("run link attempts cannot be negative");
        }
        instanceKey = instanceKey == null ? "" : instanceKey;
    }

    public enum Mode {
        SYNC,
        ASYNC
    }

    public enum State {
        PENDING,
        CLAIMED,
        APPLIED,
        FAILED
    }
}
