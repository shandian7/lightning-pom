package com.lightningpom.controlplane.pipeline;

import com.lightningpom.core.pipeline.PipelineArtifactIndex;
import java.util.List;
import java.util.UUID;

/** One upstream release source a stage resolves its artifact from. */
record ReleaseSource(
        String upstreamStageKey,
        UUID upstreamStageRunId,
        UUID buildRunId,
        UUID configId,
        List<PipelineArtifactIndex> artifacts) {}
