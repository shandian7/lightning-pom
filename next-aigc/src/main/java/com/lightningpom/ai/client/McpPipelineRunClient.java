package com.lightningpom.ai.client;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Principal;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * The pipeline-build runs, as the MCP tools expose them: reading a run, tailing a stage's log, starting a
 * definition and cancelling a running one.
 */
public interface McpPipelineRunClient {

    /** One pipeline run, with the caller's access to it decided by the owning service. */
    Map<String, Object> viewRun(Principal caller, TenantId tenant, UUID runId);

    /** The tail of one pipeline stage's log. */
    Map<String, Object> tailStageLog(
            Principal caller, TenantId tenant, UUID runId, UUID stageRunId, long afterSeq, int limit);

    /** Starts one pipeline definition. */
    Map<String, Object> startRun(
            Principal caller,
            TenantId tenant,
            UUID definitionId,
            Map<String, Object> parameters,
            int priority,
            String idempotencyKey,
            Instant now);

    /** Cancels one running pipeline. */
    Map<String, Object> cancelRun(Principal caller, TenantId tenant, UUID runId, Instant now);
}
