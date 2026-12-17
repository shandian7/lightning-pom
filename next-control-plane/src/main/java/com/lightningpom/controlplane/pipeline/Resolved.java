package com.lightningpom.controlplane.pipeline;

import com.lightningpom.core.pipeline.PipelineTargetKind;
import java.util.List;
import java.util.UUID;

/** The resolved execution target for one stage attempt; shared by the dispatcher, scheduler and fan-out. */
record Resolved(
        String json,
        PipelineTargetKind targetKind,
        UUID targetId,
        UUID upstreamStageRunId,
        UUID buildRunId,
        UUID configId,
        List<ReleaseSource> releaseSources) {}
