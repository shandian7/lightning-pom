package com.lightningpom.core.build;

/** Result fields of one build run: exit code, failure reason, log truncation and source revision. */
public record BuildRunOutcome(
        Integer exitCode, String failureReason, boolean logTruncated, String commitSha, String sourceRevision) {}
