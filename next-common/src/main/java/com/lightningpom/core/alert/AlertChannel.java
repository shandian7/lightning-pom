package com.lightningpom.core.alert;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** One tenant's outbound channel. The config is the sealed envelope; no plaintext column exists. */
public record AlertChannel(
        UUID id,
        TenantId tenant,
        String name,
        AlertChannelKind kind,
        AlertChannelProvider provider,
        String endpointHint,
        SealedSecret config,
        boolean enabled,
        String createdBy,
        Instant createdAt,
        String updatedBy,
        Instant updatedAt) {

    public AlertChannel {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(endpointHint, "endpointHint");
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(createdBy, "createdBy");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedBy, "updatedBy");
        Objects.requireNonNull(updatedAt, "updatedAt");
        if (kind == AlertChannelKind.EMAIL && provider != null) {
            throw new IllegalArgumentException("an email channel has no provider");
        }
        if (kind == AlertChannelKind.WEBHOOK && provider == null) {
            throw new IllegalArgumentException("a webhook channel needs a provider");
        }
    }
}
