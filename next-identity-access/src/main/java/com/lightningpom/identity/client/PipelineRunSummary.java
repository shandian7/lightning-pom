package com.lightningpom.identity.client;

import java.util.UUID;

/**
 * One pipeline run, as the pipeline-build service reports it.
 *
 * <p>The three fields are the ones a cross-tenant authorization reads: which run it is, which tenant owns
 * it, and which definition it ran.
 */
public record PipelineRunSummary(UUID id, UUID tenantId, UUID definitionId) {}
