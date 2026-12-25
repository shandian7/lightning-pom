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

import static com.lightningpom.pipeline.controlplane.pipeline.view.PipelineRunViews.PausePipeline;
import static com.lightningpom.pipeline.controlplane.pipeline.view.PipelineRunViews.RerunPipeline;
import static com.lightningpom.pipeline.controlplane.pipeline.view.PipelineRunViews.RetryStage;

import com.lightningpom.core.Uuids;
import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.pipeline.controlplane.pipeline.view.PipelineRunView;
import com.lightningpom.pipeline.controlplane.pipeline.view.PipelineRunViewAssembler;
import com.lightningpom.pipeline.controlplane.pipeline.view.PipelineRunViews.PipelineCancelView;
import com.lightningpom.pipeline.controlplane.pipeline.view.PipelineRunViews.PipelineRerunAccepted;
import com.lightningpom.pipeline.core.pipeline.PipelineCancelOutcome;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRetryAccepted;
import com.lightningpom.pipeline.core.usecase.ReadPipelineRerunSourceUseCase;
import com.lightningpom.pipeline.core.usecase.RetryPipelineStageUseCase;
import com.lightningpom.pipeline.core.usecase.RunPipelineUseCase;
import java.net.URI;
import java.time.Clock;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/** Response shaping for the run retry, rerun, pause and stage-retry routes, kept beside the route table. */
final class PipelineRunResponses {

    private PipelineRunResponses() {}

    static ResponseEntity<PipelineRerunAccepted> retry(
            RunPipelineUseCase runs,
            PipelineRunViewAssembler views,
            ReadPipelineRerunSourceUseCase rerunSources,
            Clock clock,
            Principal caller,
            String runId,
            RerunPipeline body) {
        PipelineRun original = rerunSources.read(caller, Uuids.repository(runId));
        if (original.execution().definitionFormatVersion() != 2) {
            throw new PipelineConflictException("v1 runs use the rerun operation", null);
        }
        return accepted(runs, views, clock, caller, original, body);
    }

    static PipelineRunView pause(
            RunPipelineUseCase runs,
            PipelineRunViewAssembler views,
            Clock clock,
            Principal caller,
            String runId,
            PausePipeline body) {
        return views.runView(runs.pause(
                caller,
                caller.tenant(),
                Uuids.repository(runId),
                body == null ? null : body.reason(),
                clock.instant()));
    }

    static ResponseEntity<PipelineCancelView> cancel(
            RunPipelineUseCase runs, PipelineRunViewAssembler views, Clock clock, Principal caller, String runId) {
        var result = runs.cancel(caller, caller.tenant(), Uuids.repository(runId), clock.instant());
        return ResponseEntity.status(
                        result.outcome() == PipelineCancelOutcome.ACCEPTED ? HttpStatus.ACCEPTED : HttpStatus.OK)
                .body(views.cancel(result));
    }

    static ResponseEntity<PipelineRerunAccepted> accepted(
            RunPipelineUseCase runs,
            PipelineRunViewAssembler views,
            Clock clock,
            Principal caller,
            PipelineRun original,
            RerunPipeline body) {
        boolean current = body != null && Boolean.TRUE.equals(body.useCurrentDefinition());
        PipelineDefinitionSnapshot selected = current ? null : views.snapshotOf(original);
        var result = runs.rerun(
                caller,
                caller.tenant(),
                original.id(),
                current,
                selected,
                current ? null : original.definitionSnapshotJson(),
                body == null ? null : body.idempotencyKey(),
                clock.instant());
        return ResponseEntity.accepted()
                .location(URI.create("/api/v1/pipeline-runs/" + result.run().id()))
                .body(views.rerunAccepted(result.run().id()));
    }

    static ResponseEntity<PipelineStageRetryAccepted> retryStage(
            RetryPipelineStageUseCase stageRetries,
            Clock clock,
            Principal caller,
            String runId,
            String stageRunId,
            RetryStage body) {
        PipelineStageRetryAccepted accepted = stageRetries.retry(
                caller,
                caller.tenant(),
                Uuids.repository(runId),
                Uuids.repository(stageRunId),
                body == null ? null : body.instanceKey(),
                body == null ? null : body.targetKey(),
                body == null ? null : body.idempotencyKey(),
                clock.instant());
        return ResponseEntity.accepted().body(accepted);
    }
}
