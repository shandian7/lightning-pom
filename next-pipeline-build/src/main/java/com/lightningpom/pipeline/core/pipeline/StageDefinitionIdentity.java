package com.lightningpom.pipeline.core.pipeline;

import com.lightningpom.core.pipeline.PipelineStageKind;
import java.util.UUID;

/** Which stage definition this is and where it sits in the definition. */
public record StageDefinitionIdentity(
        UUID id,
        UUID tenantId,
        UUID definitionId,
        String stageKey,
        PipelineStageKind kind,
        int positionIndex,
        int configVersion) {}
