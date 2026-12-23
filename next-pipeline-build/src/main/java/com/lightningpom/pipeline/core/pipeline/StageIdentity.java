package com.lightningpom.pipeline.core.pipeline;

import java.util.UUID;

/** Which stage row this is: its own id, tenant/run, stage key, attempt and target key. */
public record StageIdentity(
        UUID id, UUID tenantId, UUID runId, UUID stageDefinitionId, String stageKey, int attempt, String targetKey) {}
