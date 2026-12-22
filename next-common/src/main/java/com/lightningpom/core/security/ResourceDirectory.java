package com.lightningpom.core.security;

import com.lightningpom.core.TenantId;
import java.util.Set;
import java.util.UUID;

/**
 * Proves that CUSTOM scope ids name rows this tenant can actually reach.
 *
 * <p>Only resource types with a stable tenant-scoped id are asked; history and ephemeral rows deliberately do
 * not implement this port, because "the row is gone" is not the same as "the id is foreign".
 */
public interface ResourceDirectory {

    /** The subset of {@code ids} with no row for this tenant; empty means all were found. */
    Set<UUID> missing(TenantId tenant, ResourceType type, Set<UUID> ids);
}
