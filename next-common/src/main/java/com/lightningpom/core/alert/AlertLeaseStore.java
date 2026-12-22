package com.lightningpom.core.alert;

import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.List;

/**
 * The per-tenant evaluator lease. One instance at a time evaluates a tenant; a dead instance's lease expires
 * and the next scan takes it over.
 */
public interface AlertLeaseStore {

    /** Tenants with enabled rules whose lease is absent or expired, least recently evaluated first. */
    List<TenantId> due(Instant now, int limit);

    boolean claim(TenantId tenant, String owner, Instant now, Instant until);

    /** Releases the claim and records when this tenant was last evaluated. */
    void finish(TenantId tenant, String owner, Instant now);
}
