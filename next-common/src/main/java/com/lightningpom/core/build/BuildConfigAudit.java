package com.lightningpom.core.build;

import java.time.Instant;

/** Creation and update audit fields of one build configuration. */
public record BuildConfigAudit(Instant createdAt, String createdBy, Instant updatedAt, String updatedBy) {}
