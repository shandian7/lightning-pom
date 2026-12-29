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
import com.lightningpom.core.pipeline.PipelineDagDisabledException;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineFormatUnsupportedException;
import com.lightningpom.core.pipeline.PipelineLimitExceededException;
import com.lightningpom.pipeline.core.pipeline.PipelineChainEvent;
import com.lightningpom.pipeline.core.pipeline.PipelineChainInvalidException;
import com.lightningpom.pipeline.core.pipeline.PipelineChainStore;
import com.lightningpom.pipeline.core.pipeline.PipelineChainTrigger;
import com.lightningpom.pipeline.core.pipeline.PipelineChainValidator;
import com.lightningpom.pipeline.core.pipeline.PipelineConditionInvalidException;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionQueries;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionRevisionStore;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineIdempotencyConflictException;
import com.lightningpom.pipeline.core.pipeline.PipelineJson;
import com.lightningpom.pipeline.core.pipeline.PipelineOutput;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunQueries;
import com.lightningpom.pipeline.core.pipeline.PipelineStartResult;
import com.lightningpom.pipeline.core.pipeline.StageRefInvalidException;
import com.lightningpom.pipeline.core.usecase.RunPipelineUseCase;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** The transactional dispatch decision for one claimed chain event, with the event ledger and grant checks. */
final class PipelineChainDispatchPlanner {

    @FunctionalInterface
    interface MarkStarted {
        Decision markStarted(PipelineChainEvent event, String token, UUID downstreamRunId, Instant now);
    }

    @FunctionalInterface
    interface EdgeResolver {
        ResolvedEdge resolveEdge(PipelineChainEvent event, PipelineChainTrigger chain, Instant now);
    }

    private final PipelineChainStore chains;
    private final PipelineRunQueries runs;
    private final PipelineDefinitionQueries definitions;
    private final PipelineDefinitionRevisionStore revisions;
    private final RunPipelineUseCase startRuns;
    private final PipelineFeatures features;
    private final PipelineMetrics metrics;
    private final Duration eventTtl;
    private final int maxChainDepth;
    private final boolean deliveryFailureAffectsRun;

    @SuppressWarnings("PMD.ExcessiveParameterList")
    PipelineChainDispatchPlanner(
            PipelineChainStore chains,
            PipelineRunQueries runs,
            PipelineDefinitionQueries definitions,
            PipelineDefinitionRevisionStore revisions,
            RunPipelineUseCase startRuns,
            PipelineFeatures features,
            PipelineMetrics metrics,
            Duration eventTtl,
            int maxChainDepth,
            boolean deliveryFailureAffectsRun) {
        this.chains = chains;
        this.runs = runs;
        this.definitions = definitions;
        this.revisions = revisions;
        this.startRuns = startRuns;
        this.features = features;
        this.metrics = metrics;
        this.eventTtl = eventTtl;
        this.maxChainDepth = maxChainDepth;
        this.deliveryFailureAffectsRun = deliveryFailureAffectsRun;
    }

    Decision decide(
            PipelineChainEvent event,
            String token,
            String idempotencyKey,
            Instant now,
            MarkStarted markStarted,
            EdgeResolver edgeResolver) {
        PipelineChainTrigger chain =
                chains.find(event.tenantId(), event.chainTriggerId()).orElse(null);
        if (chain == null) {
            return Decision.skip("CHAIN_DISABLED");
        }
        String blocker = chainBlockerReason(chain, event, now, eventTtl);
        if (blocker != null) {
            return Decision.skip(blocker);
        }
        ResolvedEdge edge = edgeResolver.resolveEdge(event, chain, now);
        if (edge.blocker() != null) {
            return Decision.skip(edge.blocker());
        }
        if (!chains.lockDownstream(edge.downstreamTenantId(), event.downstreamDefinitionId())) {
            return Decision.skip("PIPELINE_NOT_FOUND");
        }
        PipelineRun existing = runs.findRunByIdempotency(
                        edge.downstreamTenantId(), event.downstreamDefinitionId(), idempotencyKey)
                .orElse(null);
        if (existing != null) {
            return markStarted.markStarted(event, token, existing.id(), now);
        }
        TargetResolution resolution = resolveTargets(event, chain, edge, now);
        if (resolution.decision() != null) {
            return resolution.decision();
        }
        return startOrDefer(event, token, idempotencyKey, chain, edge, resolution.targets(), now, markStarted);
    }

    /** The upstream/downstream facts a dispatch needs, or the skip that makes them unnecessary. */
    private TargetResolution resolveTargets(
            PipelineChainEvent event, PipelineChainTrigger chain, ResolvedEdge edge, Instant now) {
        PipelineRun upstream =
                runs.findRun(event.tenantId(), event.upstreamRunId()).orElse(null);
        PipelineDefinition downstream = definitions
                .findDefinition(edge.downstreamTenantId(), event.downstreamDefinitionId())
                .orElse(null);
        if (upstream == null || downstream == null) {
            return TargetResolution.skip("PIPELINE_NOT_FOUND");
        }
        String blocker = upstreamBlocker(chain, upstream, downstream);
        if (blocker != null) {
            return TargetResolution.skip(blocker);
        }
        PipelineDefinitionSnapshot upstreamSnapshot = PipelineChainPayloads.snapshot(upstream);
        Map<String, Object> context = PipelineChainPayloads.context(upstream, now);
        if (upstreamSnapshot == null || context == null) {
            return TargetResolution.skip("CHAIN_PAYLOAD_INVALID");
        }
        List<PipelineOutput> outputs = upstreamSnapshot.stages().stream()
                .flatMap(stage -> stage.orchestration().outputs().stream())
                .toList();
        PipelineDefinitionSnapshot downstreamSnapshot = requireDownstreamSnapshot(chain, edge, downstream);
        if (downstreamSnapshot == null || !formatSupported(downstreamSnapshot)) {
            return TargetResolution.skip(downstreamSnapshot == null ? "PIPELINE_NOT_FOUND" : "CHAIN_DISABLED");
        }
        ParameterResolution mapped =
                resolveParameters(chain, upstreamSnapshot, outputs, context, downstreamSnapshot, downstream.id());
        if (mapped.blocker() != null) {
            return TargetResolution.skip(mapped.blocker());
        }
        return TargetResolution.ok(new DispatchTargets(upstream, downstream, downstreamSnapshot, mapped.parameters()));
    }

    private String upstreamBlocker(PipelineChainTrigger chain, PipelineRun upstream, PipelineDefinition downstream) {
        if (!upstream.isTerminal() || !chain.onStatus().matches(upstream.status())) {
            return "CHAIN_STATUS_CHANGED";
        }
        if (!downstream.enabled()) {
            return "PIPELINE_DISABLED";
        }
        if (upstream.execution().chainDepth() + 1 > maxChainDepth) {
            return "CHAIN_DEPTH_EXCEEDED";
        }
        if (lineageContains(upstream, downstream.id())) {
            return "CHAIN_CYCLE";
        }
        return null;
    }

    /**
     * Loads the snapshot the chain pins, or the definition's current one. A revision that vanished - or a
     * snapshot that cannot be built - leaves nothing to start, which the caller reports as a missing pipeline.
     */
    private PipelineDefinitionSnapshot requireDownstreamSnapshot(
            PipelineChainTrigger chain, ResolvedEdge edge, PipelineDefinition downstream) {
        try {
            if (chain.downstreamDefinitionVersion() == null) {
                return PipelineDefinitionSnapshot.of(downstream, deliveryFailureAffectsRun);
            }
            return revisions
                    .findSnapshot(edge.downstreamTenantId(), downstream.id(), chain.downstreamDefinitionVersion())
                    .orElse(null);
        } catch (IllegalStateException _) {
            return null;
        }
    }

    private boolean formatSupported(PipelineDefinitionSnapshot snapshot) {
        try {
            features.requireDefinition(snapshot.options().formatVersion());
            return true;
        } catch (PipelineDagDisabledException | PipelineFormatUnsupportedException _) {
            return false;
        }
    }

    /** The mapped parameters, or the blocker that makes them invalid for these payloads. */
    private ParameterResolution resolveParameters(
            PipelineChainTrigger chain,
            PipelineDefinitionSnapshot upstreamSnapshot,
            List<PipelineOutput> outputs,
            Map<String, Object> context,
            PipelineDefinitionSnapshot downstreamSnapshot,
            UUID downstreamDefinitionId) {
        try {
            if (!PipelineChainValidator.whenMatches(
                    chain, upstreamSnapshot.options().parameters(), outputs, context)) {
                return new ParameterResolution(null, "CHAIN_STATUS_CHANGED");
            }
            return new ParameterResolution(
                    PipelineChainValidator.resolveMapping(
                            chain,
                            upstreamSnapshot.options().parameters(),
                            downstreamSnapshot.options(),
                            downstreamDefinitionId,
                            context),
                    null);
        } catch (PipelineConditionInvalidException | PipelineChainInvalidException | PipelineLimitExceededException _) {
            return new ParameterResolution(null, "CHAIN_PAYLOAD_INVALID");
        }
    }

    private Decision startOrDefer(
            PipelineChainEvent event,
            String token,
            String idempotencyKey,
            PipelineChainTrigger chain,
            ResolvedEdge edge,
            DispatchTargets targets,
            Instant now,
            MarkStarted markStarted) {
        boolean busy = runs.activeRun(
                                edge.downstreamTenantId(), targets.downstream().id())
                        .isPresent()
                || chains.queuedRunCount(
                                edge.downstreamTenantId(), targets.downstream().id())
                        > 0;
        if (busy && chain.onBusy() == PipelineChainTrigger.OnBusy.SKIP) {
            return Decision.skip("DOWNSTREAM_ACTIVE");
        }
        if (chains.queuedRunCount(
                        edge.downstreamTenantId(), targets.downstream().id())
                >= 100) {
            return Decision.skip("QUEUE_FULL");
        }
        if (busy && targets.downstreamSnapshot().options().formatVersion() == 1) {
            if (chains.queuedEventCount(event.tenantId(), targets.downstream().id()) >= 100) {
                return Decision.skip("QUEUE_FULL");
            }
            return chains.deferEvent(event.tenantId(), event.id(), token, now.plusSeconds(5), now)
                    ? Decision.deferred()
                    : Decision.retry();
        }
        try {
            PipelineStartResult started = startRuns.startChain(
                    com.lightningpom.core.TenantId.parse(
                            edge.downstreamTenantId().toString()),
                    targets.downstream().id(),
                    targets.downstreamSnapshot(),
                    PipelineJson.writeSnapshot(targets.downstreamSnapshot()),
                    targets.parameters(),
                    5,
                    idempotencyKey,
                    chain.id(),
                    targets.upstream().id(),
                    targets.upstream().execution().rootRunId(),
                    targets.upstream().execution().chainDepth(),
                    chain.queueTtlSeconds(),
                    now);
            metrics.chainDispatched(
                    targets.upstream().execution().chainDepth() + 1, Duration.between(event.createdAt(), now));
            return markStarted.markStarted(event, token, started.run().id(), now);
        } catch (PipelineConflictException _) {
            return recoverFromConflict(event, token, idempotencyKey, chain, edge, targets, now, markStarted);
        } catch (PipelineConditionInvalidException
                | PipelineChainInvalidException
                | PipelineLimitExceededException
                | PipelineIdempotencyConflictException
                | StageRefInvalidException _) {
            metrics.expressionError();
            return Decision.skip("CHAIN_PAYLOAD_INVALID");
        }
    }

    /** A concurrent writer won the idempotency race: answer with its run, or defer/retry as the trigger asks. */
    private Decision recoverFromConflict(
            PipelineChainEvent event,
            String token,
            String idempotencyKey,
            PipelineChainTrigger chain,
            ResolvedEdge edge,
            DispatchTargets targets,
            Instant now,
            MarkStarted markStarted) {
        PipelineRun replayed = runs.findRunByIdempotency(
                        edge.downstreamTenantId(), targets.downstream().id(), idempotencyKey)
                .orElse(null);
        if (replayed != null) {
            return markStarted.markStarted(event, token, replayed.id(), now);
        }
        if (chain.onBusy() == PipelineChainTrigger.OnBusy.QUEUE) {
            if (targets.downstreamSnapshot().options().formatVersion() == 1) {
                return chains.deferEvent(event.tenantId(), event.id(), token, now.plusSeconds(5), now)
                        ? Decision.deferred()
                        : Decision.retry();
            }
            return Decision.retry();
        }
        return Decision.skip("DOWNSTREAM_ACTIVE");
    }

    static String chainBlockerReason(
            PipelineChainTrigger chain, PipelineChainEvent event, Instant now, Duration eventTtl) {
        if (!chain.enabled()) {
            return "CHAIN_DISABLED";
        }
        if (!chain.onStatus().matches(event.upstreamStatus())
                || !chain.downstreamDefinitionId().equals(event.downstreamDefinitionId())) {
            return "CHAIN_STATUS_CHANGED";
        }
        if (!now.isBefore(event.createdAt().plus(eventTtl))) {
            return "CHAIN_STALE";
        }
        return null;
    }

    private boolean lineageContains(PipelineRun upstream, UUID downstreamDefinitionId) {
        Set<UUID> visited = new HashSet<>();
        PipelineRun current = upstream;
        while (current != null && visited.size() <= 64 && visited.add(current.id())) {
            if (current.definitionId().equals(downstreamDefinitionId)) {
                return true;
            }
            current = current.execution().parentRunId() == null
                    ? null
                    : runs.findRun(current.tenantId(), current.execution().parentRunId())
                            .orElse(null);
        }
        return visited.size() > 64;
    }

    record Decision(PipelineChainEvent.State state, String reason, UUID downstreamRunId, boolean shouldRetry) {
        static Decision skip(String reason) {
            return new Decision(PipelineChainEvent.State.SKIPPED, reason, null, false);
        }

        static Decision retry() {
            return new Decision(PipelineChainEvent.State.CLAIMED, null, null, true);
        }

        static Decision deferred() {
            return new Decision(PipelineChainEvent.State.PENDING, null, null, false);
        }

        static Decision started(UUID downstreamRunId) {
            return new Decision(PipelineChainEvent.State.STARTED, null, downstreamRunId, false);
        }
    }

    record ResolvedEdge(UUID downstreamTenantId, String blocker) {}

    private record DispatchTargets(
            PipelineRun upstream,
            PipelineDefinition downstream,
            PipelineDefinitionSnapshot downstreamSnapshot,
            Map<String, Object> parameters) {}

    private record TargetResolution(Decision decision, DispatchTargets targets) {
        private static TargetResolution skip(String reason) {
            return new TargetResolution(Decision.skip(reason), null);
        }

        private static TargetResolution ok(DispatchTargets targets) {
            return new TargetResolution(null, targets);
        }
    }

    private record ParameterResolution(Map<String, Object> parameters, String blocker) {}
}
