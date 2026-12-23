package com.lightningpom.pipeline.core.pipeline;

import java.util.UUID;

/** The execution target and the artifacts/replies this stage row points at. */
public record StageTarget(
        PipelineTargetKind targetKind,
        UUID targetId,
        UUID upstreamStageRunId,
        UUID buildRunId,
        UUID releaseBatchId,
        UUID scriptRunId,
        UUID commandRunId,
        UUID notificationDeliveryId,
        UUID runnerId) {}
