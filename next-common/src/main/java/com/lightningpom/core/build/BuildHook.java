package com.lightningpom.core.build;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * The webhook door of one build configuration: the sealed secret a caller must sign with, and who last set it.
 *
 * <p>One hook per configuration - the primary key says so - because a second secret would make "which one
 * signed this" a question the receiver answers by trying both. Rotation is an update of this row, not a
 * second row; clearing it removes the door entirely.
 */
public record BuildHook(TenantId tenant, UUID configId, SealedSecret secret, Instant updatedAt, String updatedBy) {

    public BuildHook {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(configId, "configId");
        Objects.requireNonNull(secret, "secret");
        Objects.requireNonNull(updatedAt, "updatedAt");
        Objects.requireNonNull(updatedBy, "updatedBy");
    }
}
