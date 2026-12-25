package com.lightningpom.pipeline.tck.support;

import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.pipeline.core.pipeline.PipelineChainEvent;
import com.lightningpom.pipeline.core.pipeline.PipelineChainTrigger;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineJson;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunIf;
import com.lightningpom.pipeline.core.pipeline.PipelineStageConfig;
import com.lightningpom.pipeline.core.pipeline.PipelineStageDefinition;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** The rows every pipeline conformance suite writes, so each adapter's run differs only in its fixture. */
public final class PipelineTckFixtures {

    public static final Instant BASE_INSTANT = Instant.parse("2026-11-20T00:00:00Z");

    private PipelineTckFixtures() {}

    /** A live v1 definition with one BUILD stage; enough for the persistence claims the TCK makes. */
    public static PipelineDefinition definition(UUID tenantId, String name) {
        UUID definitionId = UUID.randomUUID();
        PipelineStageConfig config = PipelineStageConfig.build(UUID.randomUUID());
        PipelineStageDefinition stage = new PipelineStageDefinition(
                UUID.randomUUID(),
                tenantId,
                definitionId,
                "build-app",
                PipelineStageKind.BUILD,
                0,
                1,
                config,
                PipelineJson.writeConfig(config),
                PipelineFailurePolicy.STOP,
                PipelineRunIf.ON_SUCCESS,
                2100,
                true,
                null,
                BASE_INSTANT,
                BASE_INSTANT);
        return new PipelineDefinition(
                definitionId,
                tenantId,
                name,
                "",
                true,
                1,
                1,
                "owner",
                BASE_INSTANT,
                "owner",
                BASE_INSTANT,
                null,
                List.of(stage));
    }

    /** A QUEUED run whose run number is allocated by the store under test, not by this fixture. */
    public static PipelineRun queuedRun(PipelineDefinition definition, String idempotencyKey) {
        PipelineDefinitionSnapshot snapshot = PipelineDefinitionSnapshot.of(definition);
        return new PipelineRun(
                UUID.randomUUID(),
                definition.tenantId(),
                definition.id(),
                1,
                PipelineJson.writeSnapshot(snapshot),
                1,
                PipelineRunStatus.QUEUED,
                PipelineTriggerSource.MANUAL,
                "owner",
                idempotencyKey,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                0,
                BASE_INSTANT,
                BASE_INSTANT);
    }

    public static PipelineChainTrigger chain(UUID tenantId, UUID upstreamDefinitionId, UUID downstreamDefinitionId) {
        return chain(tenantId, upstreamDefinitionId, downstreamDefinitionId, true);
    }

    public static PipelineChainTrigger chain(
            UUID tenantId, UUID upstreamDefinitionId, UUID downstreamDefinitionId, boolean enabled) {
        return new PipelineChainTrigger(
                UUID.randomUUID(),
                tenantId,
                upstreamDefinitionId,
                downstreamDefinitionId,
                null,
                Map.of(),
                PipelineChainTrigger.OnStatus.SUCCEEDED,
                null,
                PipelineChainTrigger.OnBusy.SKIP,
                3600,
                null,
                enabled,
                "owner",
                BASE_INSTANT,
                "owner",
                BASE_INSTANT,
                null);
    }

    public static PipelineChainEvent pendingEvent(PipelineChainTrigger chain, UUID upstreamRunId) {
        return new PipelineChainEvent(
                chain.tenantId(),
                UUID.randomUUID(),
                chain.id(),
                chain.upstreamDefinitionId(),
                chain.downstreamDefinitionId(),
                upstreamRunId,
                PipelineRunStatus.SUCCEEDED,
                chain.onStatus(),
                PipelineChainEvent.State.PENDING,
                null,
                null,
                0,
                null,
                null,
                null,
                BASE_INSTANT,
                BASE_INSTANT);
    }
}
