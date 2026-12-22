package com.lightningpom.identity.client;

import java.util.Optional;
import java.util.UUID;

/**
 * The pipeline runs, as the pipeline-build service owns them.
 */
public interface PipelineRunClient {

    /** One run, or nothing when this tenant has no such id. */
    Optional<PipelineRunSummary> findRun(UUID tenantId, UUID runId);
}
