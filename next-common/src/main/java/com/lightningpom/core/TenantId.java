package com.lightningpom.core;

import java.io.Serializable;
import java.util.Objects;
import java.util.UUID;

/**
 * Tenant scope of every query. It is a required parameter on repository methods rather than an
 * ambient lookup: LightningPom's isolation was opt-in per overload and silently fell back to a default
 * workspace when a caller forgot it, which is how cross-tenant reads became possible.
 *
 * <p>Serializable only because {@link com.lightningpom.core.security.Principal} carries one and the cluster
 * delivery's shared session store serializes the signed-in security context; nothing else in the tree
 * writes this value to a stream.
 */
public record TenantId(UUID value) implements Serializable {

    /**
     * The only tenant in a standalone deployment. Using a real id (instead of null or a magic
     * string) keeps the SQL and the tests identical to the clustered deployment.
     */
    public static final TenantId STANDALONE = new TenantId(new UUID(0L, 1L));

    public TenantId {
        Objects.requireNonNull(value, "value");
    }

    /**
     * Reads an id from its text form, from a request body or a stored column. A malformed one is refused with
     * the same sentence every other id gets, see {@link Uuids}.
     */
    public static TenantId parse(String text) {
        return new TenantId(Uuids.tenant(text));
    }

    @Override
    public String toString() {
        return value.toString();
    }
}
