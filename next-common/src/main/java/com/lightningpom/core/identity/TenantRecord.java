package com.lightningpom.core.identity;

import com.lightningpom.core.TenantId;
import java.time.Instant;

/** One tenant registry row, as the platform list returns it. */
public record TenantRecord(
        TenantId id, String displayName, TenantStatus status, TenantVisibility visibility, Instant createdAt) {}
