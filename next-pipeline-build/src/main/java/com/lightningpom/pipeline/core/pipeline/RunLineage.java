package com.lightningpom.pipeline.core.pipeline;

import java.util.UUID;

/** Parent/root lineage, depths and definition revision of one run's execution metadata. */
public record RunLineage(
        UUID parentRunId,
        UUID rootRunId,
        UUID parentStageRunId,
        int callDepth,
        int chainDepth,
        UUID chainTriggerId,
        Integer definitionRevision) {}
