package com.lightningpom.ai.core.kb;

import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.UUID;

/** One retrievable slice of a document, with the dense vector the ranker uses. */
public record KbChunk(
        TenantId tenant,
        UUID id,
        UUID datasetId,
        UUID documentId,
        String documentTitle,
        KbSourceType sourceType,
        int ordinal,
        String heading,
        String content,
        float[] embedding,
        int tokenCount,
        Instant createdAt) {}
