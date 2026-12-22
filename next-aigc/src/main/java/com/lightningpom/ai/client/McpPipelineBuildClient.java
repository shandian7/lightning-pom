package com.lightningpom.ai.client;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Principal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The build half of the pipeline-build service, as the MCP tools expose it: starting a build run and
 * publishing a succeeded run to an agent path.
 */
public interface McpPipelineBuildClient {

    /** Starts one build configuration. */
    Map<String, Object> startBuildRun(
            Principal caller, TenantId tenant, UUID configId, String requestedRunnerId, Instant now);

    /** Publishes one succeeded build run to the given agent paths. */
    Map<String, Object> startBuildRelease(
            Principal caller, TenantId tenant, UUID configId, UUID runId, List<ReleaseTarget> targets, Instant now);
}
