package com.lightningpom.core.build;

import com.lightningpom.core.TenantId;
import java.util.UUID;

/** Which release batch this is and which config/run/status it carries. */
public record ReleaseBatchIdentity(
        UUID id, TenantId tenant, UUID configId, UUID runId, BuildReleaseBatchStatus status) {}
