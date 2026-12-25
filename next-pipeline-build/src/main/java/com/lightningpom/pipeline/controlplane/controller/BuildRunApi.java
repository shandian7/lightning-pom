/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.lightningpom.pipeline.controlplane.controller;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.pipeline.controlplane.api.groups.BuildRunApiViewGroups.BuildRunViewIdentity;
import com.lightningpom.pipeline.controlplane.api.groups.BuildRunApiViewGroups.BuildRunViewRequest;
import com.lightningpom.pipeline.controlplane.api.groups.BuildRunApiViewGroups.BuildRunViewResult;
import com.lightningpom.pipeline.controlplane.api.groups.BuildRunApiViewGroups.ReleaseViewCounts;
import com.lightningpom.pipeline.controlplane.api.groups.BuildRunApiViewGroups.ReleaseViewIdentity;
import com.lightningpom.pipeline.controlplane.api.groups.BuildRunApiViewGroups.ReleaseViewOutcome;
import com.lightningpom.pipeline.controlplane.api.groups.BuildRunApiViewGroups.ReleaseViewRequest;
import com.lightningpom.pipeline.core.build.BuildRelease;
import com.lightningpom.pipeline.core.build.BuildReleaseSnapshot;
import com.lightningpom.pipeline.core.build.BuildReleaseStepEntry;
import com.lightningpom.pipeline.core.build.BuildRunSnapshot;
import com.lightningpom.protocol.BuildLogChunk;
import java.util.List;
import java.util.UUID;

record Accepted(UUID runId) {}

record StartRun(String runnerId, Boolean push) {}

record ReleaseAccepted(UUID releaseId) {}

record StartRelease(List<Target> targets, UUID preScriptId, UUID postScriptId) {}

record Target(UUID targetAgentId, String rootId, String path, Boolean replaceExisting) {}

@SuppressWarnings("PMD.ExcessiveParameterList")
record ReleaseView(
        @JsonUnwrapped ReleaseViewIdentity identity,
        @JsonUnwrapped ReleaseViewCounts counts,
        @JsonUnwrapped ReleaseViewRequest request,
        @JsonUnwrapped ReleaseViewOutcome outcome,
        List<ReleaseTargetView> targets) {
    public ReleaseView(
            UUID id,
            UUID configId,
            UUID runId,
            String status,
            int targetCount,
            int succeededCount,
            int failedCount,
            UUID preScriptId,
            UUID postScriptId,
            String requestedBy,
            long requestedAtEpochMillis,
            Long finishedAtEpochMillis,
            int artifactCount,
            long artifactBytes,
            String failureReason,
            String failureDetail,
            List<ReleaseTargetView> targets) {
        this(
                new ReleaseViewIdentity(id, configId, runId, status),
                new ReleaseViewCounts(targetCount, succeededCount, failedCount),
                new ReleaseViewRequest(
                        preScriptId, postScriptId, requestedBy, requestedAtEpochMillis, finishedAtEpochMillis),
                new ReleaseViewOutcome(artifactCount, artifactBytes, failureReason, failureDetail),
                targets);
    }

    public UUID id() {
        return identity.id();
    }

    public UUID configId() {
        return identity.configId();
    }

    public UUID runId() {
        return identity.runId();
    }

    public String status() {
        return identity.status();
    }

    public int targetCount() {
        return counts.targetCount();
    }

    public int succeededCount() {
        return counts.succeededCount();
    }

    public int failedCount() {
        return counts.failedCount();
    }

    public UUID preScriptId() {
        return request.preScriptId();
    }

    public UUID postScriptId() {
        return request.postScriptId();
    }

    public String requestedBy() {
        return request.requestedBy();
    }

    public long requestedAtEpochMillis() {
        return request.requestedAtEpochMillis();
    }

    public Long finishedAtEpochMillis() {
        return request.finishedAtEpochMillis();
    }

    public int artifactCount() {
        return outcome.artifactCount();
    }

    public long artifactBytes() {
        return outcome.artifactBytes();
    }

    public String failureReason() {
        return outcome.failureReason();
    }

    public String failureDetail() {
        return outcome.failureDetail();
    }

    static ReleaseView of(BuildReleaseSnapshot snapshot) {
        BuildReleaseBatch batch = snapshot.batch();
        return new ReleaseView(
                batch.id(),
                batch.configId(),
                batch.runId(),
                batch.status().name(),
                batch.targetCount(),
                batch.succeededCount(),
                batch.failedCount(),
                batch.preScriptId(),
                batch.postScriptId(),
                batch.requestedBy(),
                batch.requestedAt().toEpochMilli(),
                batch.finishedAt() == null ? null : batch.finishedAt().toEpochMilli(),
                batch.artifactCount(),
                batch.artifactBytes(),
                batch.failureReason(),
                batch.failureDetail(),
                snapshot.targets().stream().map(ReleaseTargetView::of).toList());
    }
}

record ReleaseTargetView(
        UUID id,
        UUID agentId,
        String rootId,
        String targetPath,
        boolean replaceExisting,
        String status,
        int artifactCount,
        long artifactBytes,
        Long startedAtEpochMillis,
        Long finishedAtEpochMillis,
        String failureReason,
        String failureDetail) {

    static ReleaseTargetView of(BuildRelease target) {
        return new ReleaseTargetView(
                target.id(),
                target.targetAgentId().value(),
                target.rootId(),
                target.targetPath(),
                target.replaceExisting(),
                target.status().name(),
                target.artifactCount(),
                target.artifactBytes(),
                target.startedAt() == null ? null : target.startedAt().toEpochMilli(),
                target.finishedAt() == null ? null : target.finishedAt().toEpochMilli(),
                target.failureReason(),
                target.failureDetail());
    }
}

record ReleaseStepView(
        long sequence,
        UUID targetId,
        UUID agentId,
        String rootId,
        String targetPath,
        String step,
        String status,
        String detail,
        long occurredAtEpochMillis) {

    static ReleaseStepView of(BuildReleaseStepEntry entry) {
        BuildRelease target = entry.target();
        return new ReleaseStepView(
                entry.step().sequence(),
                entry.step().targetId(),
                target == null ? null : target.targetAgentId().value(),
                target == null ? null : target.rootId(),
                target == null ? null : target.targetPath(),
                entry.step().kind().name(),
                entry.step().status().name(),
                entry.step().detail(),
                entry.step().occurredAt().toEpochMilli());
    }
}

record ChunkView(long sequence, String stream, String text) {}

record RunSummaryView(
        UUID id,
        long buildNo,
        String status,
        Integer exitCode,
        String failureReason,
        String commitSha,
        String sourceRevision,
        String runnerId,
        String requestedBy,
        long requestedAtEpochMillis,
        Long startedAtEpochMillis,
        Long finishedAtEpochMillis) {

    static RunSummaryView of(BuildRun run) {
        return new RunSummaryView(
                run.id(),
                run.buildNo(),
                run.status().name(),
                run.exitCode(),
                run.failureReason(),
                run.commitSha(),
                run.sourceRevision(),
                run.runnerId().toString(),
                run.requestedBy(),
                run.requestedAt().toEpochMilli(),
                run.startedAt() == null ? null : run.startedAt().toEpochMilli(),
                run.finishedAt() == null ? null : run.finishedAt().toEpochMilli());
    }
}

@SuppressWarnings("PMD.ExcessiveParameterList")
record RunView(
        @JsonUnwrapped BuildRunViewIdentity identity,
        @JsonUnwrapped BuildRunViewResult result,
        @JsonUnwrapped BuildRunViewRequest request,
        List<ChunkView> chunks) {
    public RunView(
            UUID id,
            UUID configId,
            long buildNo,
            String status,
            Integer exitCode,
            String failureReason,
            String commitSha,
            String sourceRevision,
            boolean logTruncated,
            String runnerId,
            String requestedBy,
            long requestedAtEpochMillis,
            Long startedAtEpochMillis,
            Long finishedAtEpochMillis,
            List<ChunkView> chunks) {
        this(
                new BuildRunViewIdentity(id, configId, buildNo, status),
                new BuildRunViewResult(exitCode, failureReason, commitSha, sourceRevision, logTruncated, runnerId),
                new BuildRunViewRequest(
                        requestedBy, requestedAtEpochMillis, startedAtEpochMillis, finishedAtEpochMillis),
                chunks);
    }

    public UUID id() {
        return identity.id();
    }

    public UUID configId() {
        return identity.configId();
    }

    public long buildNo() {
        return identity.buildNo();
    }

    public String status() {
        return identity.status();
    }

    public Integer exitCode() {
        return result.exitCode();
    }

    public String failureReason() {
        return result.failureReason();
    }

    public String commitSha() {
        return result.commitSha();
    }

    public String sourceRevision() {
        return result.sourceRevision();
    }

    public boolean logTruncated() {
        return result.logTruncated();
    }

    public String runnerId() {
        return result.runnerId();
    }

    public String requestedBy() {
        return request.requestedBy();
    }

    public long requestedAtEpochMillis() {
        return request.requestedAtEpochMillis();
    }

    public Long startedAtEpochMillis() {
        return request.startedAtEpochMillis();
    }

    public Long finishedAtEpochMillis() {
        return request.finishedAtEpochMillis();
    }

    static RunView of(BuildRunSnapshot snapshot) {
        BuildRun run = snapshot.run();
        return new RunView(
                run.id(),
                run.configId(),
                run.buildNo(),
                run.status().name(),
                run.exitCode(),
                run.failureReason(),
                run.commitSha(),
                run.sourceRevision(),
                run.logTruncated(),
                run.runnerId().toString(),
                run.requestedBy(),
                run.requestedAt().toEpochMilli(),
                run.startedAt() == null ? null : run.startedAt().toEpochMilli(),
                run.finishedAt() == null ? null : run.finishedAt().toEpochMilli(),
                snapshot.chunks().stream().map(RunView::chunk).toList());
    }

    private static ChunkView chunk(BuildLogChunk chunk) {
        return new ChunkView(chunk.sequence(), chunk.stream().name(), chunk.text());
    }
}
