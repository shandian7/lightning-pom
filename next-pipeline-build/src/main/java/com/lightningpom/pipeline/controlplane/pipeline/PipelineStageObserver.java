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
package com.lightningpom.pipeline.controlplane.pipeline;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildReleaseBatchStatus;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.build.BuildRunStatus;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.command.CommandRunStatus;
import com.lightningpom.core.port.BuildGateway;
import com.lightningpom.pipeline.client.CommandRun;
import com.lightningpom.pipeline.client.CommandRunStore;
import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import com.lightningpom.pipeline.core.pipeline.PipelineArtifactStore;
import com.lightningpom.pipeline.core.pipeline.PipelineLogStore;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.protocol.BuildLogChunk;
import com.lightningpom.protocol.BuildLogStream;
import java.io.IOException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** The observe half of {@link PipelineStageDispatcher}: engine log cursors, terminals and release batch rollups. */
final class PipelineStageObserver {

    private final PipelineArtifactStore artifacts;
    private final PipelineLogStore logStore;
    private final Clock clock;
    private final PipelineLogSink logs;
    private final BuildRunStore buildRuns;
    private final BuildGateway buildGateway;
    private final CommandRunStore commandRuns;
    private final BuildReleaseStore releases;
    private final PipelineArtifactCollector artifactCollector;
    private final PipelineStageDispatcher.Host host;

    @SuppressWarnings("PMD.ExcessiveParameterList")
    PipelineStageObserver(
            PipelineArtifactStore artifacts,
            PipelineLogStore logStore,
            Clock clock,
            PipelineLogSink logs,
            BuildRunStore buildRuns,
            BuildGateway buildGateway,
            CommandRunStore commandRuns,
            BuildReleaseStore releases,
            PipelineArtifactCollector artifactCollector,
            PipelineStageDispatcher.Host host) {
        this.artifacts = artifacts;
        this.logStore = logStore;
        this.clock = clock;
        this.logs = logs;
        this.buildRuns = buildRuns;
        this.buildGateway = buildGateway;
        this.commandRuns = commandRuns;
        this.releases = releases;
        this.artifactCollector = artifactCollector;
        this.host = host;
    }

    void observeBuild(PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage) {
        if (stage.buildRunId() == null) {
            return;
        }
        stage = pumpBuildLogs(run, stage);
        BuildRun build = buildRuns
                .find(TenantId.parse(run.tenantId().toString()), stage.buildRunId())
                .orElse(null);
        if (build == null || !build.isTerminal()) {
            return;
        }
        finishForBuild(run, definition, stage, build);
    }

    /** Copies new engine log chunks and returns the stage carrying the advanced cursor. */
    private PipelineStageRun pumpBuildLogs(PipelineRun run, PipelineStageRun stage) {
        for (BuildLogChunk chunk : buildGateway.chunks(stage.buildRunId().toString(), stage.buildLogCursor(), 200)) {
            if (chunk.sequence() <= stage.buildLogCursor()) {
                continue;
            }
            logs.write(run, stage, chunk.stream(), chunk.text());
            logStore.updateBuildLogCursor(
                    run.tenantId(), stage.id(), run.fencingToken(), chunk.sequence(), clock.instant());
            stage = withBuildCursor(stage, chunk.sequence());
        }
        return stage;
    }

    private void finishForBuild(
            PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage, BuildRun build) {
        if (build.status() == BuildRunStatus.UP_TO_DATE) {
            host.finishStage(run, definition, stage, PipelineStageStatus.SKIPPED, null, null, "UP_TO_DATE");
        } else if (build.status() == BuildRunStatus.CANCELLED) {
            if (run.cancelRequestedAt() == null) {
                host.finishStage(
                        run, definition, stage, PipelineStageStatus.CANCELLED, null, null, "CANCELLED_BEFORE_START");
            }
        } else if (build.status() == BuildRunStatus.FAILED) {
            host.finishStage(run, definition, stage, PipelineStageStatus.FAILED, build.failureReason(), null, null);
        } else {
            succeedWithArtifacts(run, definition, stage, build);
        }
    }

    private void succeedWithArtifacts(
            PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage, BuildRun build) {
        try {
            artifactCollector.index(run, stage, build);
            host.finishStage(run, definition, stage, PipelineStageStatus.SUCCEEDED, null, null, null);
        } catch (RuntimeException | IOException e) {
            host.finishStage(
                    run,
                    definition,
                    stage,
                    PipelineStageStatus.FAILED,
                    "ARTIFACT_UNAVAILABLE",
                    PipelineExecutor.bounded(e.getMessage()),
                    null);
        }
    }

    void observeScript(PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage, TenantId tenant) {
        if (stage.commandRunId() == null) {
            return;
        }
        CommandRun command = commandRuns.find(tenant, stage.commandRunId()).orElse(null);
        if (command == null || !command.status().isTerminal()) {
            return;
        }
        logs.write(
                run,
                stage,
                BuildLogStream.STDOUT,
                "command=" + command.commandId()
                        + " stdoutBytes=" + command.stdoutBytes() + " stderrBytes=" + command.stderrBytes()
                        + " exit=" + command.exitCode() + " status=" + command.status() + "\n");
        if (command.status() == CommandRunStatus.SUCCEEDED) {
            host.finishStage(run, definition, stage, PipelineStageStatus.SUCCEEDED, null, null, null);
        } else if (command.status() == CommandRunStatus.ABORTED) {
            if (run.cancelRequestedAt() == null) {
                host.finishStage(
                        run, definition, stage, PipelineStageStatus.CANCELLED, null, null, "CANCELLED_BEFORE_START");
            }
        } else {
            host.finishStage(
                    run,
                    definition,
                    stage,
                    PipelineStageStatus.FAILED,
                    command.status() == CommandRunStatus.TIMED_OUT ? "TIMEOUT" : command.failureReason(),
                    null,
                    null);
        }
    }

    void observeRelease(PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage, TenantId tenant) {
        List<UUID> batchIds = artifacts.releaseBatchIds(run.tenantId(), stage.id());
        if (batchIds.isEmpty() && stage.releaseBatchId() != null) {
            batchIds = List.of(stage.releaseBatchId());
        }
        if (batchIds.isEmpty()) {
            return;
        }
        List<BuildReleaseBatch> batches = new ArrayList<>();
        for (UUID batchId : batchIds) {
            BuildReleaseBatch batch = releases.findBatch(tenant, batchId).orElse(null);
            if (batch == null || !batch.status().isTerminal()) {
                return;
            }
            batches.add(batch);
        }
        PipelineStageStatus status;
        String failureReason = null;
        String failureDetail = null;
        if (batches.stream().anyMatch(batch -> batch.status() == BuildReleaseBatchStatus.FAILED)) {
            status = PipelineStageStatus.FAILED;
            BuildReleaseBatch failed = batches.stream()
                    .filter(batch -> batch.status() == BuildReleaseBatchStatus.FAILED)
                    .findFirst()
                    .orElseThrow();
            failureReason = failed.failureReason();
            failureDetail = failed.failureDetail();
        } else if (batches.stream().anyMatch(batch -> batch.status() == BuildReleaseBatchStatus.PARTIAL)) {
            status = PipelineStageStatus.PARTIAL;
        } else if (batches.stream().allMatch(batch -> batch.status() == BuildReleaseBatchStatus.CANCELLED)) {
            status = PipelineStageStatus.CANCELLED;
        } else if (batches.stream().anyMatch(batch -> batch.status() == BuildReleaseBatchStatus.CANCELLED)) {
            status = PipelineStageStatus.CANCELLED;
        } else {
            status = PipelineStageStatus.SUCCEEDED;
        }
        for (BuildReleaseBatch batch : batches) {
            logs.write(
                    run,
                    stage,
                    BuildLogStream.STDOUT,
                    "release=" + batch.id() + " status=" + batch.status() + " succeeded=" + batch.succeededCount()
                            + " failed=" + batch.failedCount() + "\n");
        }
        host.finishStage(run, definition, stage, status, failureReason, failureDetail, null);
    }

    private PipelineStageRun withBuildCursor(PipelineStageRun stage, long cursor) {
        return new PipelineStageRun(
                stage.id(),
                stage.tenantId(),
                stage.runId(),
                stage.stageDefinitionId(),
                stage.stageKey(),
                stage.attempt(),
                stage.targetKey(),
                stage.targetKind(),
                stage.targetId(),
                stage.status(),
                stage.configVersion(),
                stage.configJson(),
                stage.resolvedConfigJson(),
                stage.upstreamStageRunId(),
                stage.buildRunId(),
                stage.releaseBatchId(),
                stage.scriptRunId(),
                stage.commandRunId(),
                stage.notificationDeliveryId(),
                stage.runnerId(),
                stage.logCursor(),
                stage.logBytes(),
                cursor,
                stage.logTruncated(),
                stage.artifactCount(),
                stage.errorCode(),
                stage.errorMessage(),
                stage.reason(),
                stage.timeoutDeadlineAt(),
                stage.cancelRequestedAt(),
                stage.cancelAckToken(),
                stage.cancelAckAt(),
                stage.cancelAckResult(),
                stage.startedAt(),
                stage.endedAt(),
                stage.createdAt(),
                stage.updatedAt(),
                stage.execution());
    }
}
