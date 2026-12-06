package com.lightningpom.core.asset;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.ResolvedScope;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * The tenant-scoped store for SSH assets. Every method takes the tenant as a required argument; there
 * is deliberately no "list everything" method, because the one caller that forgot a tenant would be
 * the one that read another tenant's inventory.
 */
public interface AssetStore {

    /**
     * One page of the tenant's assets for a caller's row scope (D2). The JDBC adapter answers with
     * {@code COUNT(*)} and {@code LIMIT/OFFSET}; an adapter without a database uses
     * {@link com.lightningpom.core.page.PageSlices#of}. ASSET has no owner column, so SELF contributes
     * nothing.
     */
    /** @param query a name fragment to match, or null for the unfiltered page */
    PageResult<Asset> page(
            TenantId tenant, ResolvedScope scope, String callerId, String query, PageRequest request);

    Optional<Asset> find(TenantId tenant, UUID id);

    /** @throws AssetNameTakenException when the tenant already has an asset with that name */
    void create(Asset asset);

    /**
     * Replaces the row only when it still carries the caller's snapshot.
     *
     * @return false when another write landed between the read and this update
     */
    boolean update(Asset asset, Instant expectedUpdatedAt);

    boolean delete(TenantId tenant, UUID id);
}
