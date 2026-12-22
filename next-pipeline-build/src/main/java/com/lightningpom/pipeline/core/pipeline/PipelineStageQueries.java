package com.lightningpom.pipeline.core.pipeline;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Stage reads: the rows, their snapshots and the runner-side identity lookups.
 *
 * <p>One facet of {@link PipelineStore}. New code depends on the facet it uses instead of the aggregate
 * facade, so a read-only collaborator cannot accidentally write and a test can fake the three methods it
 * calls rather than all eighty-five.
 */
public interface PipelineStageQueries {

    List<PipelineStageRun> stages(UUID tenantId, UUID runId);

    List<PipelineStageSnapshot> runStageSnapshots(UUID tenantId, UUID runId);

    PipelineStageSnapshot stageSnapshot(UUID tenantId, UUID runId, String stageKey);

    Optional<PipelineStageRun> findStage(UUID tenantId, UUID stageRunId);

    /**
     * The stage run a runner's build belongs to, resolved from the id the machine was handed as
     * {@code BUILD_OPEN.requestId}. A runner reporting its active work knows that id and nothing else, and this
     * is the one lookup that turns the report back into a stage.
     */
    Optional<PipelineStageRun> findStageByBuildRun(UUID tenantId, UUID buildRunId);

    /** The same resolution for a script, whose runner-side identity is {@code COMMAND_DISPATCH_V2.commandId}. */
    Optional<PipelineStageRun> findStageByCommandId(UUID tenantId, String commandId);

    List<PipelineStageRun> dueStages(Instant now);
}
