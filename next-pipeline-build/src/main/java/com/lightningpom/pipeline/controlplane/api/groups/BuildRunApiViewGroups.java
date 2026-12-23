package com.lightningpom.pipeline.controlplane.api.groups;

import java.util.UUID;

public final class BuildRunApiViewGroups {

    private BuildRunApiViewGroups() {}

    public record ReleaseViewIdentity(UUID id, UUID configId, UUID runId, String status) {}

    public record ReleaseViewCounts(int targetCount, int succeededCount, int failedCount) {}

    public record ReleaseViewRequest(
            UUID preScriptId,
            UUID postScriptId,
            String requestedBy,
            long requestedAtEpochMillis,
            Long finishedAtEpochMillis) {}

    public record ReleaseViewOutcome(
            int artifactCount, long artifactBytes, String failureReason, String failureDetail) {}

    public record BuildRunViewIdentity(UUID id, UUID configId, long buildNo, String status) {}

    public record BuildRunViewResult(
            Integer exitCode,
            String failureReason,
            String commitSha,
            String sourceRevision,
            boolean logTruncated,
            String runnerId) {}

    public record BuildRunViewRequest(
            String requestedBy, long requestedAtEpochMillis, Long startedAtEpochMillis, Long finishedAtEpochMillis) {}
}
