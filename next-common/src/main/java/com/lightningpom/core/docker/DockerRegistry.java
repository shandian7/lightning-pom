package com.lightningpom.core.docker;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One private registry a tenant may pull from. The credential is an envelope this application produced:
 * the row has no plaintext column, and {@code toString} is not printed anywhere because the sealed value
 * already redacts itself.
 */
public record DockerRegistry(
        UUID id,
        TenantId tenant,
        String host,
        String username,
        SealedSecret secret,
        String createdBy,
        Instant createdAt) {

    public DockerRegistry {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(host, "host");
        Objects.requireNonNull(username, "username");
        Objects.requireNonNull(secret, "secret");
        Objects.requireNonNull(createdBy, "createdBy");
        Objects.requireNonNull(createdAt, "createdAt");
    }
}
