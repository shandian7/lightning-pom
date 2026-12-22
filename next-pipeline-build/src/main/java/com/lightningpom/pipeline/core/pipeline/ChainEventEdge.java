package com.lightningpom.pipeline.core.pipeline;

import com.lightningpom.core.pipeline.PipelineRunStatus;
import java.util.UUID;

/** The upstream run/status and downsteam definition edge one chain event carries. */
public record ChainEventEdge(
        UUID upstreamDefinitionId,
        UUID downstreamDefinitionId,
        UUID upstreamRunId,
        PipelineRunStatus upstreamStatus,
        PipelineChainTrigger.OnStatus onStatus) {}
