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

import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineSubPipeline;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.pipeline.core.pipeline.PipelineArtifactStore;
import com.lightningpom.pipeline.core.pipeline.PipelineChildRunResolver;
import com.lightningpom.pipeline.core.pipeline.PipelineConditionInvalidException;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantArtifactLinkStore;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantRunLinkStore;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineOutput;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunQueries;
import com.lightningpom.pipeline.core.pipeline.PipelineStageQueries;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineStageWriter;
import com.lightningpom.pipeline.core.pipeline.PipelineSubPipelineResolver;
import java.time.Clock;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/** The observe/finish half of {@link PipelineSubPipelineCoordinator}: child status, outputs and artifact links. */
final class SubPipelineFinishSupport {

    private final PipelineRunQueries runs;
    private final PipelineStageQueries stages;
    private final PipelineStageWriter stageWrites;
    private final PipelineArtifactStore artifactStore;
    private final UnitOfWork unitOfWork;
    private final Clock clock;
    private final ObjectMapper mapper;
    private final PipelineArtifactCollector artifactCollector;
    private final PipelineSubPipelineCoordinator.Host host;
    private final SubPipelineLaunchSupport launch;

    private PipelineCrossTenantRunLinkStore crossTenantRuns = null;
    private PipelineCrossTenantArtifactLinkStore crossTenantArtifacts = null;
    private PipelineChildRunResolver childRuns = null;

    @SuppressWarnings("PMD.ExcessiveParameterList")
    SubPipelineFinishSupport(
            PipelineRunQueries runs,
            PipelineStageQueries stages,
            PipelineStageWriter stageWrites,
            PipelineArtifactStore artifactStore,
            UnitOfWork unitOfWork,
            Clock clock,
            ObjectMapper mapper,
            PipelineArtifactCollector artifactCollector,
            PipelineSubPipelineCoordinator.Host host,
            SubPipelineLaunchSupport launch) {
        this.runs = runs;
        this.stages = stages;
        this.stageWrites = stageWrites;
        this.artifactStore = artifactStore;
        this.unitOfWork = unitOfWork;
        this.clock = clock;
        this.mapper = mapper;
        this.artifactCollector = artifactCollector;
        this.host = host;
        this.launch = launch;
    }

    void setCrossTenant(
            PipelineCrossTenantRunLinkStore crossTenantRuns,
            PipelineCrossTenantArtifactLinkStore crossTenantArtifacts) {
        this.crossTenantRuns = crossTenantRuns;
        this.crossTenantArtifacts = crossTenantArtifacts;
    }

    void setChildRuns(PipelineChildRunResolver childRuns) {
        this.childRuns = childRuns;
    }

    void observeSubPipeline(PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage) {
        PipelineChildRunResolver.ChildRun childRef = resolveChildRun(run, stage).orElse(null);
        if (childRef == null) {
            host.execute(
                    run, definition, stage, host.resolve(run, definition, stages.stages(run.tenantId(), run.id())));
            return;
        }
        PipelineRun child = runs.findRun(childRef.tenantId(), childRef.runId()).orElse(null);
        if (child == null) {
            host.finishStage(
                    run,
                    definition,
                    stage,
                    PipelineStageStatus.FAILED,
                    "SUBPIPELINE_RUN_MISSING",
                    "child pipeline run no longer exists",
                    null);
            return;
        }
        PipelineSubPipeline call = definition.orchestration().pipeline();
        if (call.mode() == PipelineSubPipeline.Mode.ASYNC) {
            if (childRef.crossTenant()) {
                host.finishStage(run, definition, stage, PipelineStageStatus.SUCCEEDED, null, null, null);
            } else {
                launch.ensureSubRunEvent(run, stage, child);
            }
            return;
        }
        if (!child.isTerminal()) {
            return;
        }
        PipelineStageStatus status = mappedChildStatus(child.status());
        if (!childRef.crossTenant()) {
            finishSameTenantChild(run, definition, stage, child, status);
            return;
        }
        finishCrossTenantChild(run, definition, stage, childRef, child, status);
    }

    private static PipelineStageStatus mappedChildStatus(PipelineRunStatus status) {
        return switch (status) {
            case SUCCEEDED -> PipelineStageStatus.SUCCEEDED;
            case FAILED -> PipelineStageStatus.FAILED;
            case PARTIAL -> PipelineStageStatus.PARTIAL;
            case CANCELLED -> PipelineStageStatus.CANCELLED;
            case ABNORMAL -> PipelineStageStatus.ABNORMAL;
            default -> PipelineStageStatus.FAILED;
        };
    }

    private void finishSameTenantChild(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageRun stage,
            PipelineRun child,
            PipelineStageStatus status) {
        if (child.status() == PipelineRunStatus.SUCCEEDED) {
            try {
                applyChildMappings(run, definition, stage, child);
                stage = stages.findStage(run.tenantId(), stage.id()).orElseThrow();
            } catch (RuntimeException failure) {
                host.finishStage(
                        run,
                        definition,
                        stage,
                        PipelineStageStatus.FAILED,
                        "SUBPIPELINE_OUTPUT_INVALID",
                        PipelineExecutor.bounded(failure.getMessage()),
                        null);
                return;
            }
        }
        host.finishStage(
                run,
                definition,
                stage,
                status,
                status == PipelineStageStatus.SUCCEEDED ? null : "SUBPIPELINE_" + child.status(),
                status == PipelineStageStatus.SUCCEEDED ? null : PipelineExecutor.bounded(child.errorMessage()),
                null);
    }

    private void finishCrossTenantChild(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageRun stage,
            PipelineChildRunResolver.ChildRun childRef,
            PipelineRun child,
            PipelineStageStatus status) {
        if (child.status() == PipelineRunStatus.SUCCEEDED) {
            String outputs;
            Map<UUID, List<UUID>> artifacts;
            try {
                outputs = mappedOutputs(definition, child);
                artifacts = artifactCollector.mapped(definition, child, host.expressionTimeout());
            } catch (RuntimeException failure) {
                finishCrossTenantSubPipeline(
                        run,
                        definition,
                        stage,
                        childRef,
                        PipelineStageStatus.FAILED,
                        "SUBPIPELINE_OUTPUT_INVALID",
                        PipelineExecutor.bounded(failure.getMessage()),
                        null,
                        Map.of());
                return;
            }
            finishCrossTenantSubPipeline(run, definition, stage, childRef, status, null, null, outputs, artifacts);
            return;
        }
        finishCrossTenantSubPipeline(
                run,
                definition,
                stage,
                childRef,
                status,
                "SUBPIPELINE_" + child.status(),
                PipelineExecutor.bounded(child.errorMessage()),
                null,
                Map.of());
    }

    @SuppressWarnings("PMD.ExcessiveParameterList")
    private void finishCrossTenantSubPipeline(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageRun stage,
            PipelineChildRunResolver.ChildRun childRef,
            PipelineStageStatus status,
            String errorCode,
            String errorMessage,
            String outputs,
            Map<UUID, List<UUID>> artifacts) {
        unitOfWork.run(() -> {
            PipelineStageRun currentStage = stage;
            if (outputs != null) {
                if (!stageWrites.setStageOutputsIfActive(
                        run.tenantId(), run.id(), currentStage.id(), run.fencingToken(), outputs, clock.instant())) {
                    if (stages.findStage(run.tenantId(), currentStage.id())
                            .filter(PipelineStageRun::isTerminal)
                            .isPresent()) {
                        crossTenantRuns.markApplied(run.tenantId(), run.id(), currentStage.id(), clock.instant());
                        return null;
                    }
                    throw new PipelineConflictException("parent stage is no longer active", null);
                }
                currentStage =
                        stages.findStage(run.tenantId(), currentStage.id()).orElseThrow();
                artifactCollector.linkCrossTenant(
                        crossTenantArtifacts,
                        childRef.linkId(),
                        childRef.tenantId(),
                        childRef.runId(),
                        run.tenantId(),
                        run.id(),
                        currentStage.id(),
                        artifacts,
                        clock.instant());
            }
            if (!host.finishStage(run, definition, currentStage, status, errorCode, errorMessage, null)) {
                if (stages.findStage(run.tenantId(), currentStage.id())
                        .filter(PipelineStageRun::isTerminal)
                        .isPresent()) {
                    crossTenantRuns.markApplied(run.tenantId(), run.id(), currentStage.id(), clock.instant());
                    return null;
                }
                throw new PipelineConflictException("parent stage left its active state", null);
            }
            crossTenantRuns.markApplied(run.tenantId(), run.id(), currentStage.id(), clock.instant());
            return null;
        });
    }

    private Optional<PipelineChildRunResolver.ChildRun> resolveChildRun(PipelineRun run, PipelineStageRun stage) {
        if (childRuns != null) {
            return childRuns.resolve(
                    run.tenantId(), run.id(), stage.id(), stage.execution().subRunId());
        }
        return stage.execution().subRunId() == null
                ? Optional.empty()
                : Optional.of(new PipelineChildRunResolver.ChildRun(
                        run.tenantId(), stage.execution().subRunId(), false, null));
    }

    private void applyChildMappings(
            PipelineRun parent, PipelineStageSnapshot definition, PipelineStageRun stage, PipelineRun child) {
        String outputs = mappedOutputs(definition, child);
        Map<UUID, List<UUID>> artifacts = artifactCollector.mapped(definition, child, host.expressionTimeout());
        unitOfWork.run(() -> {
            stageWrites.setStageOutputs(parent.tenantId(), stage.id(), outputs, clock.instant());
            artifacts.forEach((upstreamStageId, artifactIds) ->
                    artifactIds.forEach(artifactId -> artifactStore.createMappedArtifact(
                            parent.tenantId(), parent.id(), stage.id(), upstreamStageId, artifactId, clock.instant())));
        });
    }

    String mappedOutputs(PipelineStageSnapshot definition, PipelineRun child) {
        PipelineSubPipeline call = definition.orchestration().pipeline();
        PipelineDefinitionSnapshot childSnapshot = host.definitionSnapshot(child);
        Map<String, Object> outputs;
        try {
            outputs = mapper.readValue(child.execution().outputsJson(), Map.class);
        } catch (JacksonException _) {
            outputs = Map.of();
        }
        Map<String, Object> mapped = PipelineSubPipelineResolver.outputs(
                call,
                childSnapshot,
                host.graphParameters(child),
                outputs,
                artifactCollector.childArtifacts(child).byStage(),
                child.id(),
                clock.instant(),
                ZoneId.systemDefault(),
                host.expressionTimeout());
        for (PipelineOutput output : definition.orchestration().outputs()) {
            if (mapped.containsKey(output.name())
                    && !host.matchesOutputType(output.type(), mapped.get(output.name()))) {
                throw new PipelineConditionInvalidException("mapped child output type is invalid: " + output.name());
            }
        }
        return host.writeJson(mapped);
    }
}
