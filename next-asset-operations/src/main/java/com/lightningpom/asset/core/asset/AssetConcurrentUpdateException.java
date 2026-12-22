package com.lightningpom.asset.core.asset;

/**
 * The row changed between the caller's read and this write. The update carries the snapshot's timestamp in
 * its WHERE clause, so the loser learns it lost instead of silently overwriting a concurrent edit - a
 * credential rotation in particular.
 */
public class AssetConcurrentUpdateException extends RuntimeException {

    public AssetConcurrentUpdateException(String message) {
        super(message);
    }
}
