package com.lightningpom.pipeline.controlplane.api.groups;

import com.lightningpom.pipeline.core.pipeline.PipelineChainEvent;
import com.lightningpom.pipeline.core.pipeline.PipelineChainTrigger;
import java.util.UUID;

/** Grouped fields for the pipeline chain event view; kept out of the controller sources as an internal shape. */
public final class PipelineChainViewGroups {

    private PipelineChainViewGroups() {}

    public record ChainEventViewIds(
            UUID id, UUID chainTriggerId, UUID upstreamRunId, UUID upstreamDefinitionId, UUID downstreamDefinitionId) {}

    public record ChainEventViewRun(
            com.lightningpom.core.pipeline.PipelineRunStatus upstreamStatus,
            PipelineChainTrigger.OnStatus onStatus,
            PipelineChainEvent.State state,
            String reason,
            UUID downstreamRunId) {}

    public record ChainEventViewMeta(
            int attempts, Long nextAttemptAtEpochMillis, long createdAtEpochMillis, long updatedAtEpochMillis) {}
}
