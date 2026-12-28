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
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantArtifactLinkStore;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantRunLink;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantRunLinkStore;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionRevisionStore;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.pipeline.core.pipeline.PipelineSubPipelineCallResolver;
import com.lightningpom.pipeline.core.pipeline.PipelineSubRunEvent;
import com.lightningpom.pipeline.core.pipeline.PipelineSubRunEventStore;
import com.lightningpom.pipeline.core.usecase.RunPipelineUseCase;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.ObjectMapper;

/**
 * Coordinates same-tenant and cross-tenant sub-pipeline calls, cycle/depth guards, output/artifact mappings,
 * and durable async event/link replay.
 */
final class PipelineSubPipelineCoordinator {

    private static final Logger LOG = LoggerFactory.getLogger(PipelineSubPipelineCoordinator.class);

    interface Host {
        void execute(PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage, Resolved resolved);

        Resolved resolve(PipelineRun run, PipelineStageSnapshot definition, java.util.List<PipelineStageRun> existing);

        boolean finishStage(
                PipelineRun run,
                PipelineStageSnapshot definition,
                PipelineStageRun stage,
                PipelineStageStatus status,
                String code,
                String message,
                String reason);

        PipelineStageSnapshot definition(PipelineDefinitionSnapshot snapshot, String stageKey);

        com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot definitionSnapshot(PipelineRun run);

        java.util.Map<String, Object> graphParameters(PipelineRun run);

        java.util.Map<String, java.util.Map<String, Object>> graphOutputs(java.util.List<PipelineStageRun> aggregates);

        java.util.Set<String> ancestorKeys(
                com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot snapshot, String stageKey);

        java.util.Map<String, Object> instanceMatrixValues(PipelineStageRun stage);

        java.util.Map<String, Object> instanceRepeatValues(PipelineStageRun stage);

        boolean matchesOutputType(com.lightningpom.core.pipeline.PipelineParameter.Type type, Object value);

        String writeJson(Object value);

        com.lightningpom.core.pipeline.PipelineFeatures features();

        java.time.Duration expressionTimeout();
    }

    private final PipelineStore store;
    private final UnitOfWork unitOfWork;
    private final PipelineMetrics metrics;
    private final PipelineArtifactCollector artifactCollector;
    private final Host host;
    private final SubPipelineLaunchSupport launch;
    private final SubPipelineFinishSupport finish;
    private PipelineSubRunEventStore subRunEvents = null;
    private PipelineCrossTenantRunLinkStore crossTenantRuns = null;
    private PipelineCrossTenantArtifactLinkStore crossTenantArtifacts = null;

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
        this.metrics = metrics;
        this.artifactCollector = artifactCollector;
        this.host = host;
        this.launch = new SubPipelineLaunchSupport(store, store, store, store, identity, logs, host, clock);
        this.launch.setObserver(this::observeSubPipeline);
        this.finish = new SubPipelineFinishSupport(
                store, store, store, store, unitOfWork, clock, mapper, artifactCollector, host, launch);
    }

    void configureComposition(
            PipelineDefinitionRevisionStore revisionStore,
            PipelineSubRunEventStore subRunEvents,
            RunPipelineUseCase runPipelines) {
        this.subRunEvents = subRunEvents;
        launch.setComposition(revisionStore, subRunEvents, runPipelines);
    }

    void configureCrossTenant(
            PipelineSubPipelineCallResolver callResolver,
            PipelineCrossTenantRunLinkStore crossTenantRuns,
            PipelineCrossTenantArtifactLinkStore crossTenantArtifacts) {
        this.crossTenantRuns = crossTenantRuns;
        this.crossTenantArtifacts = crossTenantArtifacts;
        launch.setCrossTenant(callResolver, crossTenantRuns);
        finish.setCrossTenant(crossTenantRuns, crossTenantArtifacts);
        finish.setChildRuns(new com.lightningpom.pipeline.core.pipeline.PipelineChildRunResolver(crossTenantRuns));
    }

    void startSubPipeline(PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage) {
        launch.startSubPipeline(run, definition, stage);
    }

    void observeSubPipeline(PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage) {
        finish.observeSubPipeline(run, definition, stage);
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
                    String outputs = finish.mappedOutputs(definition, child);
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
                    String outputs = finish.mappedOutputs(definition, child);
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
}
