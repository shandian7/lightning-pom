package com.lightningpom.core.kb;

import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.UUID;

/** A tenant-owned retrieval scope: documents and chunks belong to exactly one dataset. */
public record KbDataset(
        TenantId tenant,
        UUID id,
        String name,
        String description,
        int topK,
        double scoreThreshold,
        KbDatasetStatus status,
        String createdBy,
        Instant createdAt,
        Instant updatedAt) {}
