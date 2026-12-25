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
import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineFormatUnsupportedException;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineParameter;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineSubPipeline;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.pipeline.core.pipeline.PipelineChildRunResolver;
import com.lightningpom.pipeline.core.pipeline.PipelineConditionInvalidException;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantArtifactLinkStore;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantRunLink;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantRunLinkStore;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionRevisionStore;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineDisabledException;
import com.lightningpom.pipeline.core.pipeline.PipelineGrantExpiredException;
import com.lightningpom.pipeline.core.pipeline.PipelineGrantInvalidException;
import com.lightningpom.pipeline.core.pipeline.PipelineGrantRequiredException;
import com.lightningpom.pipeline.core.pipeline.PipelineJson;
import com.lightningpom.pipeline.core.pipeline.PipelineOutput;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRowRole;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineStartResult;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.pipeline.core.pipeline.PipelineSubPipelineCallResolver;
import com.lightningpom.pipeline.core.pipeline.PipelineSubPipelineResolver;
import com.lightningpom.pipeline.core.pipeline.PipelineSubRunEvent;
import com.lightningpom.pipeline.core.pipeline.PipelineSubRunEventStore;
import com.lightningpom.pipeline.core.usecase.RunPipelineUseCase;
import com.lightningpom.protocol.BuildLogStream;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * Coordinates same-tenant and cross-tenant sub-pipeline calls, cycle/depth guards, output/artifact mappings,
 * and durable async event/link replay.
 */
final class PipelineSubPipelineCoordinator {

    private static final Logger LOG = LoggerFactory.getLogger(PipelineSubPipelineCoordinator.class);

    interface Host {
        void execute(PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage, Resolved resolved);

        Resolved resolve(PipelineRun run, PipelineStageSnapshot definition, List<PipelineStageRun> existing);

        boolean finishStage(
                PipelineRun run,
                PipelineStageSnapshot definition,
                PipelineStageRun stage,
                PipelineStageStatus status,
                String code,
                String message,
                String reason);

        PipelineStageSnapshot definition(PipelineDefinitionSnapshot snapshot, String stageKey);

        PipelineDefinitionSnapshot definitionSnapshot(PipelineRun run);

        Map<String, Object> graphParameters(PipelineRun run);

        Map<String, Map<String, Object>> graphOutputs(List<PipelineStageRun> aggregates);

        Set<String> ancestorKeys(PipelineDefinitionSnapshot snapshot, String stageKey);

        Map<String, Object> instanceMatrixValues(PipelineStageRun stage);

        Map<String, Object> instanceRepeatValues(PipelineStageRun stage);

        boolean matchesOutputType(PipelineParameter.Type type, Object value);

        String writeJson(Object value);

        PipelineFeatures features();

        Duration expressionTimeout();
    }

    private final PipelineStore store;
    private final UnitOfWork unitOfWork;
    private final Clock clock;
    private final ObjectMapper mapper;
    private final PipelineExecutionIdentity identity;
    private final PipelineLogSink logs;
    private final PipelineMetrics metrics;
    private final PipelineArtifactCollector artifactCollector;
    private final Host host;

    private PipelineDefinitionRevisionStore revisionStore;
    private PipelineSubRunEventStore subRunEvents;
    private RunPipelineUseCase runPipelines;
    private PipelineSubPipelineCallResolver callResolver;
    private PipelineCrossTenantRunLinkStore crossTenantRuns;
    private PipelineCrossTenantArtifactLinkStore crossTenantArtifacts;
    private PipelineChildRunResolver childRuns;

    PipelineSubPipelineCoordinator(
            PipelineStore store,
            UnitOfWork unitOfWork,
            Clock clock,
            ObjectMapper mapper,
            PipelineExecutionIdentity identity,
            PipelineLogSink logs,
            PipelineMetrics metrics,
            PipelineArtifactCollector artifactCollector,
            Host host) {
        this.store = store;
        this.unitOfWork = unitOfWork;
        this.clock = clock;
        this.mapper = mapper;
        this.identity = identity;
        this.logs = logs;
        this.metrics = metrics;
        this.artifactCollector = artifactCollector;
        this.host = host;
    }

    void configureComposition(
            PipelineDefinitionRevisionStore revisionStore,
            PipelineSubRunEventStore subRunEvents,
            RunPipelineUseCase runPipelines) {
        this.revisionStore = revisionStore;
        this.subRunEvents = subRunEvents;
        this.runPipelines = runPipelines;
    }

    void configureCrossTenant(
            PipelineSubPipelineCallResolver callResolver,
            PipelineCrossTenantRunLinkStore crossTenantRuns,
            PipelineCrossTenantArtifactLinkStore crossTenantArtifacts) {
        this.callResolver = callResolver;
        this.crossTenantRuns = crossTenantRuns;
        this.crossTenantArtifacts = crossTenantArtifacts;
        this.childRuns = new PipelineChildRunResolver(crossTenantRuns);
    }

    void startSubPipeline(PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage) {
        PipelineSubPipeline call = definition.orchestration().pipeline();
        if (call == null || runPipelines == null) {
            failSubPipeline(run, definition, stage, "sub-pipelines are not configured");
            return;
        }
        if (!host.features().subpipelines()) {
            failSubPipeline(run, definition, stage, "sub-pipelines are disabled");
            return;
        }
        if (crossTenantRuns != null) {
            PipelineCrossTenantRunLink existing =
                    crossTenantRuns.find(run.tenantId(), run.id(), stage.id()).orElse(null);
            if (existing != null) {
                observeSubPipeline(run, definition, stage);
                return;
            }
        }
        try {
            PipelineSubPipelineCallResolver.ResolvedCall resolved = resolveSubPipelineCall(run, call);
            UUID targetDefinitionId = UUID.fromString(call.definitionId());
            int depth = run.execution().callDepth() + 1;
            DefinitionRef target = new DefinitionRef(resolved.tenant().value(), targetDefinitionId);
            if (depth > 8 || ancestorDefinitions(run).contains(target)) {
                throw new PipelineConditionInvalidException("sub-pipeline cycle or depth limit");
            }
            List<PipelineStageRun> stageRuns = store.stages(run.tenantId(), run.id());
            List<PipelineStageRun> aggregates = stageRuns.stream()
                    .filter(row -> row.rowRole() == PipelineStageRowRole.AGGREGATE)
                    .toList();
            Map<String, Object> parameters = PipelineSubPipelineResolver.parameters(
                    call,
                    host.definitionSnapshot(run),
                    host.graphParameters(run),
                    aggregates,
                    host.graphOutputs(aggregates),
                    host.ancestorKeys(host.definitionSnapshot(run), definition.stageKey()),
                    run.id(),
                    run.execution().chainDepth(),
                    run.triggerSource(),
                    run.triggeredBy(),
                    clock.instant(),
                    ZoneId.systemDefault(),
                    host.instanceMatrixValues(stage),
                    host.instanceRepeatValues(stage),
                    host.expressionTimeout());
            PipelineStartResult started =
                    launchSubRun(run, stage, call, resolved, targetDefinitionId, depth, parameters);
            boolean cached = linkSubRun(run, stage, started, resolved.crossTenant());
            logs.write(
                    run,
                    stage,
                    BuildLogStream.STDOUT,
                    "sub-run=" + started.run().id() + " childTenant="
                            + started.run().tenantId() + " mode=" + call.mode() + "\n");
            if (call.mode() == PipelineSubPipeline.Mode.ASYNC) {
                if (!resolved.crossTenant()) {
                    ensureSubRunEvent(run, stage, started.run());
                }
                host.finishStage(run, definition, stage, PipelineStageStatus.SUCCEEDED, null, null, null);
            }
        } catch (RuntimeException failure) {
            host.finishStage(
                    run,
                    definition,
                    stage,
                    PipelineStageStatus.FAILED,
                    subPipelineSubmitError(failure),
                    PipelineExecutor.bounded(failure.getMessage()),
                    null);
        }
    }

    private void failSubPipeline(
            PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage, String message) {
        host.finishStage(run, definition, stage, PipelineStageStatus.FAILED, "SUBPIPELINE_DISABLED", message, null);
    }

    private PipelineStartResult launchSubRun(
            PipelineRun run,
            PipelineStageRun stage,
            PipelineSubPipeline call,
            PipelineSubPipelineCallResolver.ResolvedCall resolved,
            UUID targetDefinitionId,
            int depth,
            Map<String, Object> parameters) {
        String key =
                "sub:" + run.id() + ":" + stage.id() + ":" + stage.execution().instanceKey();
        if (resolved.crossTenant()) {
            RunPipelineUseCase.CrossTenantParent parent = new RunPipelineUseCase.CrossTenantParent(
                    run.tenantId(),
                    run.id(),
                    stage.id(),
                    run.definitionId(),
                    resolved.grantId(),
                    stage.execution().instanceKey(),
                    depth,
                    run.execution().chainDepth(),
                    PipelineCrossTenantRunLink.Mode.valueOf(call.mode().name()));
            return identity.run(
                    run,
                    () -> runPipelines.startCrossTenantSubPipeline(
                            resolved.tenant(),
                            targetDefinitionId,
                            resolved.snapshot(),
                            PipelineJson.writeSnapshot(resolved.snapshot()),
                            parameters,
                            run.execution().priority(),
                            key,
                            parent,
                            clock.instant()));
        }
        return identity.run(
                run,
                () -> runPipelines.startSubPipeline(
                        resolved.tenant(),
                        targetDefinitionId,
                        resolved.snapshot(),
                        PipelineJson.writeSnapshot(resolved.snapshot()),
                        parameters,
                        run.execution().priority(),
                        key,
                        run.triggeredBy(),
                        run.id(),
                        run.execution().rootRunId(),
                        stage.id(),
                        depth,
                        run.execution().chainDepth(),
                        clock.instant()));
    }

    /** Links the child run to its parent stage row; a cross-tenant cache miss degrades to a warning. */
    private boolean linkSubRun(
            PipelineRun run, PipelineStageRun stage, PipelineStartResult started, boolean crossTenant) {
        boolean cached;
        try {
            cached = store.linkStageSubRun(
                    run.tenantId(),
                    stage.id(),
                    run.fencingToken(),
                    started.run().id(),
                    clock.instant());
        } catch (DataAccessException failure) {
            if (!crossTenant) {
                throw failure;
            }
            LOG.warn(
                    "cross-tenant sub-run cache write failed parentTenant={} parentRun={} stage={} childTenant={} childRun={}",
                    run.tenantId(),
                    run.id(),
                    stage.id(),
                    started.run().tenantId(),
                    started.run().id(),
                    failure);
            cached = false;
        }
        if (!cached && !crossTenant) {
            throw new PipelineConflictException("parent stage left its active state", null);
        }
        if (!cached) {
            LOG.warn(
                    "cross-tenant sub-run cache was not linked parentTenant={} parentRun={} stage={} childTenant={} childRun={}",
                    run.tenantId(),
                    run.id(),
                    stage.id(),
                    started.run().tenantId(),
                    started.run().id());
        }
        return cached;
    }

    void observeSubPipeline(PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage) {
        PipelineChildRunResolver.ChildRun childRef = resolveChildRun(run, stage).orElse(null);
        if (childRef == null) {
            host.execute(run, definition, stage, host.resolve(run, definition, store.stages(run.tenantId(), run.id())));
            return;
        }
        PipelineRun child = store.findRun(childRef.tenantId(), childRef.runId()).orElse(null);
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
                ensureSubRunEvent(run, stage, child);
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
                stage = store.findStage(run.tenantId(), stage.id()).orElseThrow();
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

    void replaySubRunEvents(Instant now) {
        if (subRunEvents == null) {
            return;
        }
        for (PipelineSubRunEvent event : subRunEvents.due(now, 200)) {
            PipelineRun pendingChild =
                    store.findRun(event.tenantId(), event.subRunId()).orElse(null);
            if (pendingChild == null || !pendingChild.isTerminal()) {
                continue;
            }
            String token = UUID.randomUUID().toString();
            if (!subRunEvents.claim(event.tenantId(), event.id(), token, now.plusSeconds(30), now)) {
                continue;
            }
            try {
                PipelineRun child =
                        store.findRun(event.tenantId(), event.subRunId()).orElse(null);
                if (child == null || !child.isTerminal()) {
                    continue;
                }
                PipelineRun parent =
                        store.findRun(event.tenantId(), event.parentRunId()).orElse(null);
                PipelineStageRun stage = parent == null
                        ? null
                        : store.findStage(event.tenantId(), event.parentStageRunId())
                                .orElse(null);
                if (parent == null || stage == null) {
                    subRunEvents.failed(event.tenantId(), event.id(), token, now);
                    continue;
                }
                PipelineStageSnapshot definition = host.definition(host.definitionSnapshot(parent), stage.stageKey());
                if (definition == null || definition.orchestration().pipeline() == null) {
                    subRunEvents.failed(event.tenantId(), event.id(), token, now);
                    continue;
                }
                boolean applied = unitOfWork.run(() -> {
                    if (!subRunEvents.applied(event.tenantId(), event.id(), token, now)) {
                        return false;
                    }
                    String outputs = mappedOutputs(definition, child);
                    store.setStageOutputs(event.tenantId(), stage.id(), outputs, now);
                    if (stage.aggregateStageRunId() != null) {
                        store.setStageOutputs(event.tenantId(), stage.aggregateStageRunId(), outputs, now);
                    }
                    artifactCollector
                            .mapped(definition, child, host.expressionTimeout())
                            .forEach((upstreamStageId, artifactIds) ->
                                    artifactIds.forEach(artifactId -> store.createMappedArtifact(
                                            event.tenantId(),
                                            parent.id(),
                                            stage.id(),
                                            upstreamStageId,
                                            artifactId,
                                            now)));
                    return true;
                });
                if (applied) {
                    metrics.subRunFinished(child.status());
                }
            } catch (RuntimeException failure) {
                subRunEvents.failed(event.tenantId(), event.id(), token, now);
                LOG.warn("sub-run event replay failed for {}", event.id(), failure);
            }
        }
    }

    void replayCrossTenantLinks(Instant now) {
        if (crossTenantRuns == null || crossTenantArtifacts == null) {
            return;
        }
        for (PipelineCrossTenantRunLink link : crossTenantRuns.due(now, 200)) {
            String token = UUID.randomUUID().toString();
            if (!crossTenantRuns.claim(
                    link.parentTenantId(),
                    link.parentRunId(),
                    link.parentStageRunId(),
                    token,
                    now.plusSeconds(30),
                    now)) {
                continue;
            }
            try {
                PipelineRun child = store.findRun(link.childTenantId(), link.childRunId())
                        .orElseThrow(
                                () -> new PipelineConflictException("cross-tenant child run no longer exists", null));
                PipelineRun parent = store.findRun(link.parentTenantId(), link.parentRunId())
                        .orElseThrow(
                                () -> new PipelineConflictException("cross-tenant parent run no longer exists", null));
                PipelineStageRun stage = store.findStage(link.parentTenantId(), link.parentStageRunId())
                        .orElseThrow(() ->
                                new PipelineConflictException("cross-tenant parent stage no longer exists", null));
                PipelineStageSnapshot definition = host.definition(host.definitionSnapshot(parent), stage.stageKey());
                if (definition == null || definition.orchestration().pipeline() == null) {
                    throw new PipelineConflictException("cross-tenant parent stage is no longer a sub-pipeline", null);
                }
                boolean applied = unitOfWork.run(() -> {
                    if (!crossTenantRuns.applied(
                            link.parentTenantId(), link.parentRunId(), link.parentStageRunId(), token, now)) {
                        return false;
                    }
                    String outputs = mappedOutputs(definition, child);
                    store.setStageOutputs(link.parentTenantId(), stage.id(), outputs, now);
                    if (stage.aggregateStageRunId() != null) {
                        store.setStageOutputs(link.parentTenantId(), stage.aggregateStageRunId(), outputs, now);
                    }
                    artifactCollector.linkCrossTenant(
                            crossTenantArtifacts,
                            link.id(),
                            link.childTenantId(),
                            link.childRunId(),
                            link.parentTenantId(),
                            link.parentRunId(),
                            link.parentStageRunId(),
                            artifactCollector.mapped(definition, child, host.expressionTimeout()),
                            now);
                    return true;
                });
                if (applied) {
                    metrics.crossTenantLinkApplied(child.status());
                }
            } catch (RuntimeException failure) {
                String error = failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
                if (link.attempts() + 1 >= 8) {
                    if (crossTenantRuns.failed(
                            link.parentTenantId(), link.parentRunId(), link.parentStageRunId(), token, error, now)) {
                        metrics.crossTenantLinkFailed();
                    }
                    LOG.warn("cross-tenant sub-run replay failed permanently for {}", link.id(), failure);
                } else {
                    long delaySeconds = Math.min(300, 1L << Math.min(link.attempts(), 8));
                    if (crossTenantRuns.retry(
                            link.parentTenantId(),
                            link.parentRunId(),
                            link.parentStageRunId(),
                            token,
                            error,
                            now.plusSeconds(delaySeconds),
                            now)) {
                        metrics.crossTenantLinkRetried();
                    }
                    LOG.warn("cross-tenant sub-run replay failed for {}; retry scheduled", link.id(), failure);
                }
            }
        }
    }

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
                if (!store.setStageOutputsIfActive(
                        run.tenantId(), run.id(), currentStage.id(), run.fencingToken(), outputs, clock.instant())) {
                    if (store.findStage(run.tenantId(), currentStage.id())
                            .filter(PipelineStageRun::isTerminal)
                            .isPresent()) {
                        crossTenantRuns.markApplied(run.tenantId(), run.id(), currentStage.id(), clock.instant());
                        return null;
                    }
                    throw new PipelineConflictException("parent stage is no longer active", null);
                }
                currentStage =
                        store.findStage(run.tenantId(), currentStage.id()).orElseThrow();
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
                if (store.findStage(run.tenantId(), currentStage.id())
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

    private PipelineSubPipelineCallResolver.ResolvedCall resolveSubPipelineCall(
            PipelineRun run, PipelineSubPipeline call) {
        if (callResolver != null) {
            return callResolver.resolve(
                    TenantId.parse(run.tenantId().toString()),
                    run.definitionId(),
                    UUID.fromString(call.definitionId()),
                    call.version());
        }
        TenantId tenant = TenantId.parse(run.tenantId().toString());
        return new PipelineSubPipelineCallResolver.ResolvedCall(
                tenant, childSnapshot(run.tenantId(), call), null, false);
    }

    private static String subPipelineSubmitError(RuntimeException failure) {
        if (failure instanceof PipelineGrantExpiredException) {
            return "SUBPIPELINE_GRANT_EXPIRED";
        }
        if (failure instanceof PipelineGrantRequiredException || failure instanceof PipelineGrantInvalidException) {
            return "SUBPIPELINE_GRANT_REQUIRED";
        }
        return "SUBPIPELINE_SUBMIT_FAILED";
    }

    private PipelineDefinitionSnapshot childSnapshot(UUID tenantId, PipelineSubPipeline call) {
        UUID definitionId = UUID.fromString(call.definitionId());
        if (call.version() == null) {
            PipelineDefinition definition = store.findDefinition(tenantId, definitionId)
                    .orElseThrow(() -> new PipelineNotFoundException("sub-pipeline definition does not exist"));
            if (!definition.enabled()) {
                throw new PipelineDisabledException("sub-pipeline definition is disabled");
            }
            return PipelineDefinitionSnapshot.ofAll(definition);
        }
        if (revisionStore == null) {
            throw new PipelineFormatUnsupportedException("sub-pipeline revisions are not configured");
        }
        PipelineDefinitionSnapshot snapshot = revisionStore
                .findSnapshot(tenantId, definitionId, call.version().intValue())
                .orElseThrow(() -> new PipelineFormatUnsupportedException("sub-pipeline revision is unavailable"));
        if (!snapshot.enabled()) {
            throw new PipelineDisabledException("sub-pipeline revision is disabled");
        }
        return snapshot;
    }

    private Set<DefinitionRef> ancestorDefinitions(PipelineRun run) {
        Set<DefinitionRef> definitions = new HashSet<>();
        PipelineRun current = run;
        for (int depth = 0; current != null && depth <= 8; depth++) {
            if (!definitions.add(new DefinitionRef(current.tenantId(), current.definitionId()))) {
                break;
            }
            if (current.execution().parentRunId() != null) {
                current = store.findRun(current.tenantId(), current.execution().parentRunId())
                        .orElse(null);
            } else if (crossTenantRuns != null) {
                PipelineCrossTenantRunLink link = crossTenantRuns
                        .findByChild(current.tenantId(), current.id())
                        .orElse(null);
                current = link == null
                        ? null
                        : store.findRun(link.parentTenantId(), link.parentRunId())
                                .orElse(null);
            } else {
                current = null;
            }
        }
        return definitions;
    }

    private record DefinitionRef(UUID tenantId, UUID definitionId) {}

    private void ensureSubRunEvent(PipelineRun parent, PipelineStageRun stage, PipelineRun child) {
        if (subRunEvents == null
                || subRunEvents
                        .find(parent.tenantId(), parent.id(), stage.id(), child.id())
                        .isPresent()) {
            return;
        }
        subRunEvents.create(new PipelineSubRunEvent(
                parent.tenantId(),
                UUID.randomUUID(),
                parent.id(),
                stage.id(),
                child.id(),
                PipelineSubRunEvent.State.PENDING,
                host.writeJson(Map.of("subRunId", child.id().toString())),
                null,
                null,
                null,
                clock.instant()));
    }

    private void applyChildMappings(
            PipelineRun parent, PipelineStageSnapshot definition, PipelineStageRun stage, PipelineRun child) {
        String outputs = mappedOutputs(definition, child);
        Map<UUID, List<UUID>> artifacts = artifactCollector.mapped(definition, child, host.expressionTimeout());
        unitOfWork.run(() -> {
            store.setStageOutputs(parent.tenantId(), stage.id(), outputs, clock.instant());
            artifacts.forEach(
                    (upstreamStageId, artifactIds) -> artifactIds.forEach(artifactId -> store.createMappedArtifact(
                            parent.tenantId(), parent.id(), stage.id(), upstreamStageId, artifactId, clock.instant())));
        });
    }

    private String mappedOutputs(PipelineStageSnapshot definition, PipelineRun child) {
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
