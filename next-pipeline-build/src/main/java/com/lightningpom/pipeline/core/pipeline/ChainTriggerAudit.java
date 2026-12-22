package com.lightningpom.pipeline.core.pipeline;

import java.time.Instant;

/** Creation, update and soft-delete audit fields of one chain trigger. */
public record ChainTriggerAudit(
        String createdBy, Instant createdAt, String updatedBy, Instant updatedAt, Instant deletedAt) {}
