package com.lightningpom.pipeline.controlplane.controller;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineChainViewGroups.ChainEventViewIds;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineChainViewGroups.ChainEventViewMeta;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineChainViewGroups.ChainEventViewRun;
import com.lightningpom.pipeline.core.pipeline.PipelineChainEvent;
import com.lightningpom.pipeline.core.pipeline.PipelineChainTrigger;
import java.util.UUID;

@SuppressWarnings("PMD.ExcessiveParameterList")
public record ChainEventView(
        @JsonUnwrapped ChainEventViewIds ids,
        /** Readable name when this tenant owns the downstream definition; null for a grant-based chain. */
        String downstreamPipelineName,
        @JsonUnwrapped ChainEventViewRun run,
        @JsonUnwrapped ChainEventViewMeta meta) {
    public ChainEventView(
            UUID id,
            UUID chainTriggerId,
            UUID upstreamRunId,
            UUID upstreamDefinitionId,
            UUID downstreamDefinitionId,
            /** Readable name when this tenant owns the downstream definition; null for a grant-based chain. */
            String downstreamPipelineName,
            com.lightningpom.core.pipeline.PipelineRunStatus upstreamStatus,
            PipelineChainTrigger.OnStatus onStatus,
            PipelineChainEvent.State state,
            String reason,
            UUID downstreamRunId,
            int attempts,
            Long nextAttemptAtEpochMillis,
            long createdAtEpochMillis,
            long updatedAtEpochMillis) {
        this(
                new ChainEventViewIds(id, chainTriggerId, upstreamRunId, upstreamDefinitionId, downstreamDefinitionId),
                downstreamPipelineName,
                new ChainEventViewRun(upstreamStatus, onStatus, state, reason, downstreamRunId),
                new ChainEventViewMeta(attempts, nextAttemptAtEpochMillis, createdAtEpochMillis, updatedAtEpochMillis));
    }

    public UUID id() {
        return ids.id();
    }

    public UUID chainTriggerId() {
        return ids.chainTriggerId();
    }

    public UUID upstreamRunId() {
        return ids.upstreamRunId();
    }

    public UUID upstreamDefinitionId() {
        return ids.upstreamDefinitionId();
    }

    public UUID downstreamDefinitionId() {
        return ids.downstreamDefinitionId();
    }

    public com.lightningpom.core.pipeline.PipelineRunStatus upstreamStatus() {
        return run.upstreamStatus();
    }

    public PipelineChainTrigger.OnStatus onStatus() {
        return run.onStatus();
    }

    public PipelineChainEvent.State state() {
        return run.state();
    }

    public String reason() {
        return run.reason();
    }

    public UUID downstreamRunId() {
        return run.downstreamRunId();
    }

    public int attempts() {
        return meta.attempts();
    }

    public Long nextAttemptAtEpochMillis() {
        return meta.nextAttemptAtEpochMillis();
    }

    public long createdAtEpochMillis() {
        return meta.createdAtEpochMillis();
    }

    public long updatedAtEpochMillis() {
        return meta.updatedAtEpochMillis();
    }
}
