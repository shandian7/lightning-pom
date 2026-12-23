package com.lightningpom.asset.core.asset;

import java.util.UUID;

/**
 * Drops whatever idle SSH connections a pool holds for one asset.
 *
 * <p>A host-key reset is the one moment a connection that was accepted under the old pin must not be handed
 * to the next request, even though the pool key already carries the pin: clearing the pin first and pinning
 * the same key again later would otherwise let a session opened before the reset be reused after it, without
 * the verifier having run in between. The use case states the fact; the adapter that owns the pool decides
 * what dropping means.
 */
@FunctionalInterface
public interface AssetSessionInvalidator {

    /** The no-op used by tests and deployments without a pool. */
    AssetSessionInvalidator NONE = assetId -> {};

    void evict(UUID assetId);
}
