package com.lightningpom.pipeline.core.pipeline;

/** The stage row's status, log/artifact counters and failure/reason fields. */
public record StageOutcome(
        PipelineStageStatus status,
        long logCursor,
        long logBytes,
        long buildLogCursor,
        boolean logTruncated,
        int artifactCount,
        String errorCode,
        String errorMessage,
        String reason) {}
