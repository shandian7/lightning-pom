package com.lightningpom.pipeline.client;

import com.lightningpom.core.TenantId;
import java.util.Optional;
import java.util.UUID;

/**
 * The script library the pipeline service reads.
 *
 * <p>The library itself is owned by the asset-operations service; this port is what the pipeline service
 * asks it for. The tenant is an argument of every call rather than an attribute of the store, so a caller
 * that forgot one cannot read another tenant's scripts.
 */
public interface ScriptStore {

    /** The script named by {@code id}, or empty when this tenant holds no such script. */
    Optional<Script> find(TenantId tenant, UUID id);
}
