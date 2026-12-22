package com.lightningpom.pipeline.core.pipeline;

import java.util.UUID;

/** Which queue item this is and what run/stage it belongs to. */
public record QueueSubject(
        UUID id,
        UUID tenantId,
        PipelineQueueItem.SubjectType subjectType,
        UUID subjectId,
        UUID runId,
        UUID stageRunId) {}
