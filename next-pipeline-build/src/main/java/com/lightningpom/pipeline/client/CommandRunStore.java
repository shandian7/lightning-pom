package com.lightningpom.pipeline.client;

import com.lightningpom.core.TenantId;
import java.util.Optional;
import java.util.UUID;

/**
 * The command-run rows the pipeline service reads.
 *
 * <p>The rows belong to the asset-operations service; a pipeline stage reads one to learn how the command
 * it dispatched ended. The tenant is an argument of every call, so a run of another tenant is simply absent.
 */
public interface CommandRunStore {

    /** The run named by {@code id}, or empty when this tenant holds no such run. */
    Optional<CommandRun> find(TenantId tenant, UUID id);
}
