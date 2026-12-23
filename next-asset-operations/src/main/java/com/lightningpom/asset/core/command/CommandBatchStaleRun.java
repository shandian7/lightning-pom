package com.lightningpom.asset.core.command;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import java.util.UUID;

/**
 * A linked target whose run is still QUEUED past the stale window: the executor died before it could mark the
 * run running, so the command never ran. Carries the tenant (from the batch) so the dispatcher can close the
 * run row without a second lookup.
 */
public record CommandBatchStaleRun(TenantId tenant, UUID batchId, AgentId agent, UUID runId) {}
