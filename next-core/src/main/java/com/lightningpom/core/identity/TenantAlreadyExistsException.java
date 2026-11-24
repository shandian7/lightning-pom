package com.lightningpom.core.identity;

import com.lightningpom.core.TenantId;

/**
 * Raised when a tenant id is already registered.
 *
 * <p>Carried rather than turned into a boolean because the caller of {@code create} is minting a fresh id and
 * cannot recover: reaching this line means a collision was attempted, which is worth naming in the answer.
 */
public class TenantAlreadyExistsException extends RuntimeException {

    public TenantAlreadyExistsException(TenantId tenant) {
        super("tenant " + tenant + " already exists");
    }
}
