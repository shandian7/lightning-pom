package com.lightningpom.core.build;

import com.lightningpom.core.TenantId;
import java.util.UUID;

/** Which release target row this is and which batch/tenant/config/run it belongs to. */
public record BuildReleaseIdentity(
        UUID id, UUID batchId, TenantId tenant, UUID configId, UUID runId, BuildReleaseStatus status) {}
