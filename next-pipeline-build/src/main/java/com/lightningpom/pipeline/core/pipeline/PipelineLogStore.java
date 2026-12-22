package com.lightningpom.pipeline.core.pipeline;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The append-only stage log: chunks, the build cursor and retention collection.
 *
 * <p>One facet of {@link PipelineStore}. New code depends on the facet it uses instead of the aggregate
 * facade, so a read-only collaborator cannot accidentally write and a test can fake the three methods it
 * calls rather than all eighty-five.
 */
public interface PipelineLogStore {

    void appendLog(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            long runToken,
            long seqStart,
            long seqEnd,
            String content,
            long bytes,
            Instant at);

    boolean updateBuildLogCursor(UUID tenantId, UUID stageRunId, long runToken, long cursor, Instant at);

    boolean markLogTruncated(UUID tenantId, UUID stageRunId, long runToken, Instant at);

    List<PipelineStageLogChunk> logs(UUID tenantId, UUID stageRunId, Integer attempt, long afterSeq, int limit);

    int collectLogs(Instant before);
}
