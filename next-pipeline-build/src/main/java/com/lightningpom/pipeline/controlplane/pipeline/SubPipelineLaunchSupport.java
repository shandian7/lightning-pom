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
import com.lightningpom.core.pipeline.PipelineFormatUnsupportedException;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineSubPipeline;
import com.lightningpom.pipeline.core.pipeline.PipelineConditionInvalidException;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantRunLink;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantRunLinkStore;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionQueries;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionRevisionStore;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineDisabledException;
import com.lightningpom.pipeline.core.pipeline.PipelineGrantExpiredException;
import com.lightningpom.pipeline.core.pipeline.PipelineGrantInvalidException;
import com.lightningpom.pipeline.core.pipeline.PipelineGrantRequiredException;
import com.lightningpom.pipeline.core.pipeline.PipelineJson;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunQueries;
import com.lightningpom.pipeline.core.pipeline.PipelineStageQueries;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRowRole;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineStageWriter;
import com.lightningpom.pipeline.core.pipeline.PipelineStartResult;
import com.lightningpom.pipeline.core.pipeline.PipelineSubPipelineCallResolver;
import com.lightningpom.pipeline.core.pipeline.PipelineSubPipelineResolver;
import com.lightningpom.pipeline.core.pipeline.PipelineSubRunEvent;
import com.lightningpom.pipeline.core.pipeline.PipelineSubRunEventStore;
import com.lightningpom.pipeline.core.usecase.RunPipelineUseCase;
import com.lightningpom.protocol.BuildLogStream;
import java.time.Clock;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;

/** The launch half of {@link PipelineSubPipelineCoordinator}: resolution, cycle guards, child runs and links. */
final class SubPipelineLaunchSupport {

    private static final Logger LOG = LoggerFactory.getLogger(SubPipelineLaunchSupport.class);

    private final PipelineDefinitionQueries definitions;
    private final PipelineRunQueries runs;
    private final PipelineStageQueries stages;
    private final PipelineStageWriter stageWrites;
    private final PipelineExecutionIdentity identity;
    private final PipelineLogSink logs;
    private final PipelineSubPipelineCoordinator.Host host;
    private final Clock clock;

    private PipelineDefinitionRevisionStore revisionStore = null;
    private PipelineSubRunEventStore subRunEvents = null;
    private RunPipelineUseCase runPipelines = null;
    private PipelineSubPipelineCallResolver callResolver = null;
    private PipelineCrossTenantRunLinkStore crossTenantRuns = null;

    SubPipelineLaunchSupport(
            PipelineDefinitionQueries definitions,
            PipelineRunQueries runs,
            PipelineStageQueries stages,
            PipelineStageWriter stageWrites,
            PipelineExecutionIdentity identity,
            PipelineLogSink logs,
            PipelineSubPipelineCoordinator.Host host,
            Clock clock) {
        this.definitions = definitions;
        this.runs = runs;
        this.stages = stages;
        this.stageWrites = stageWrites;
        this.identity = identity;
        this.logs = logs;
        this.host = host;
        this.clock = clock;
    }

    @FunctionalInterface
    interface Observer {
        void observe(PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage);
    }

    private Observer observer = null;

    void setObserver(Observer observer) {
        this.observer = observer;
    }

    void setComposition(
            PipelineDefinitionRevisionStore revisionStore,
            PipelineSubRunEventStore subRunEvents,
            RunPipelineUseCase runPipelines) {
        this.revisionStore = revisionStore;
        this.subRunEvents = subRunEvents;
        this.runPipelines = runPipelines;
    }

    void setCrossTenant(PipelineSubPipelineCallResolver callResolver, PipelineCrossTenantRunLinkStore crossTenantRuns) {
        this.callResolver = callResolver;
        this.crossTenantRuns = crossTenantRuns;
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
                observer.observe(run, definition, stage);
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
            List<PipelineStageRun> stageRuns = stages.stages(run.tenantId(), run.id());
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
            linkSubRun(run, stage, started, resolved.crossTenant());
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
            cached = stageWrites.linkStageSubRun(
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
            PipelineDefinition definition = definitions
                    .findDefinition(tenantId, definitionId)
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
                current = runs.findRun(current.tenantId(), current.execution().parentRunId())
                        .orElse(null);
            } else if (crossTenantRuns != null) {
                PipelineCrossTenantRunLink link = crossTenantRuns
                        .findByChild(current.tenantId(), current.id())
                        .orElse(null);
                current = link == null
                        ? null
                        : runs.findRun(link.parentTenantId(), link.parentRunId())
                                .orElse(null);
            } else {
                current = null;
            }
        }
        return definitions;
    }

    void ensureSubRunEvent(PipelineRun parent, PipelineStageRun stage, PipelineRun child) {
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

    record DefinitionRef(UUID tenantId, UUID definitionId) {}
}
