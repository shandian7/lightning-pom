package com.lightningpom.core.build;

import com.lightningpom.core.TenantId;
import java.util.Optional;
import java.util.UUID;

/** The hook rows. A configuration has at most one, and the row is replaced rather than versioned. */
public interface BuildHookStore {

    Optional<BuildHook> find(TenantId tenant, UUID configId);

    /** Inserts or replaces the row for its configuration. */
    void save(BuildHook hook);

    boolean delete(TenantId tenant, UUID configId);
}
