package com.lightningpom.ai.core.kb;

import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.UUID;

/** One SOP, manual or ticket in the tenant's knowledge base. */
public record KbDocument(
        TenantId tenant,
        UUID id,
        UUID datasetId,
        String title,
        KbSourceType sourceType,
        String sourceRef,
        int chunkCount,
        String createdBy,
        Instant createdAt,
        Instant updatedAt) {}
