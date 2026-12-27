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

import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.core.pipeline.PipelineDagDisabledException;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineFormatUnsupportedException;
import com.lightningpom.core.pipeline.PipelineGrant;
import com.lightningpom.core.pipeline.PipelineGrantStore;
import com.lightningpom.core.pipeline.PipelineGrantValidator;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.pipeline.core.pipeline.PipelineChainEvent;
import com.lightningpom.pipeline.core.pipeline.PipelineChainStore;
import com.lightningpom.pipeline.core.pipeline.PipelineChainTrigger;
import com.lightningpom.pipeline.core.pipeline.PipelineChainValidator;
import com.lightningpom.pipeline.core.pipeline.PipelineConditionInvalidException;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionRevisionStore;
import com.lightningpom.pipeline.core.pipeline.PipelineDisabledException;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.pipeline.core.pipeline.StageRefInvalidException;
import com.lightningpom.pipeline.core.usecase.RunPipelineUseCase;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Claims durable chain events and starts at most one idempotent downstream run per event. */
@Component
@ConditionalOnProperty(name = "lightningpom.pipeline.enabled", havingValue = "true", matchIfMissing = true)
public class PipelineChainReconciler {

    public static final String DISPATCH = "pipeline.chain.fire";
    public static final String SKIP = "pipeline.chain.skip";
    public static final String FAIL = "pipeline.chain.fail";

    private static final Logger LOG = LoggerFactory.getLogger(PipelineChainReconciler.class);
    private static final int SCAN_LIMIT = 200;
    private static final int MAX_ATTEMPTS = 8;

    private final PipelineChainStore chains;
    private final PipelineStore runs;
    private final PipelineGrantStore grants;
    private final PipelineFeatures features;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final PipelineMetrics metrics;
    private final Clock clock;
    private final Duration claimLease;
    private final Duration retention;
    private final Duration eventTtl;
    private final PipelineChainDispatchPlanner planner;

    public PipelineChainReconciler(
            PipelineChainStore chains,
            PipelineStore runs,
            PipelineDefinitionRevisionStore revisions,
            PipelineGrantStore grants,
            RunPipelineUseCase startRuns,
            PipelineFeatures features,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            PipelineMetrics metrics,
            Clock clock,
            @Value("${lightningpom.pipeline.chain-claim-seconds:60}") Duration claimLease,
            @Value("${lightningpom.pipeline.chain.retention-days:30}") Duration retention,
            @Value("${lightningpom.pipeline.chain.event-ttl-seconds:3600}") Duration eventTtl,
            @Value("${lightningpom.pipeline.chain.max-depth:16}") int maxChainDepth,
            @Value("${lightningpom.pipeline.notify.delivery-failure-affects-run:false}")
                    boolean deliveryFailureAffectsRun) {
        this.chains = chains;
        this.runs = runs;
        this.grants = grants;
        this.features = features;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.metrics = metrics;
        this.clock = clock;
        this.claimLease = claimLease == null || claimLease.isZero() || claimLease.isNegative()
                ? Duration.ofSeconds(60)
                : claimLease;
        this.retention =
                retention == null || retention.isZero() || retention.isNegative() ? Duration.ofDays(30) : retention;
        this.eventTtl = eventTtl == null || eventTtl.isZero() || eventTtl.isNegative() ? Duration.ofHours(1) : eventTtl;
        this.planner = new PipelineChainDispatchPlanner(
                chains,
                runs,
                runs,
                revisions,
                startRuns,
                features,
                metrics,
                eventTtl,
                maxChainDepth <= 0 ? PipelineChainValidator.MAX_CHAIN_DEPTH : maxChainDepth,
                deliveryFailureAffectsRun);
    }

    @Scheduled(fixedDelayString = "${lightningpom.pipeline.chain-dispatch-millis:5000}")
    public void scan() {
        PermissionContext.legacyEntry("scheduler.pipelineChainReconciler.scan", this::scanBody);
    }

    private void scanBody() {
        try {
            dispatchDue(clock.instant());
        } catch (DataAccessException failure) {
            metrics.schedulerFailed(failure.getClass().getSimpleName());
            LOG.warn("pipeline chain dispatch pass failed", failure);
        }
    }

    @Scheduled(fixedDelayString = "${lightningpom.pipeline.chain-retention-scan-millis:86400000}")
    public void cleanup() {
        PermissionContext.legacyEntry("scheduler.pipelineChainReconciler.cleanup", this::cleanupBody);
    }

    private void cleanupBody() {
        try {
            if (features.chains()) {
                chains.deleteEventsBefore(clock.instant().minus(retention));
            }
        } catch (DataAccessException failure) {
            metrics.schedulerFailed(failure.getClass().getSimpleName());
            LOG.warn("pipeline chain retention pass failed", failure);
        }
    }

    public void dispatchDue(Instant now) {
        if (!features.chains()) {
            return;
        }
        for (PipelineChainEvent event : chains.claimDueEvents(now, now.plus(claimLease), SCAN_LIMIT)) {
            process(event, event.claimToken(), now);
        }
    }

    private void process(PipelineChainEvent event, String token, Instant now) {
        PipelineChainTrigger declared =
                chains.find(event.tenantId(), event.chainTriggerId()).orElse(null);
        if (declared == null) {
            skip(event, token, "CHAIN_DISABLED", now);
            return;
        }
        String blocker = PipelineChainDispatchPlanner.chainBlockerReason(declared, event, now, eventTtl);
        if (blocker != null) {
            skip(event, token, blocker, now);
            return;
        }
        var edge = resolveEdge(event, declared, now);
        if (edge.blocker() != null) {
            skip(event, token, edge.blocker(), now);
            return;
        }
        String idempotencyKey = idempotencyKey(event);
        PipelineRun existing = runs.findRunByIdempotency(
                        edge.downstreamTenantId(), event.downstreamDefinitionId(), idempotencyKey)
                .orElse(null);
        if (existing != null) {
            markStarted(event, token, existing.id(), now);
            return;
        }
        try (MDC.MDCCloseable tenant =
                        MDC.putCloseable("tenantId", event.tenantId().toString());
                MDC.MDCCloseable run =
                        MDC.putCloseable("runId", event.upstreamRunId().toString());
                MDC.MDCCloseable chain =
                        MDC.putCloseable("chainId", event.chainTriggerId().toString());
                MDC.MDCCloseable grant = MDC.putCloseable(
                        "grantId",
                        declared.grantId() == null ? "" : declared.grantId().toString())) {
            PipelineChainDispatchPlanner.Decision decision = unitOfWork.run(
                    () -> planner.decide(event, token, idempotencyKey, now, this::markStarted, this::resolveEdge));
            if (decision.state() == PipelineChainEvent.State.STARTED) {
                metrics.chainEvent(decision.state(), null);
            } else if (decision.state() == PipelineChainEvent.State.SKIPPED) {
                skip(event, token, decision.reason(), now);
            } else if (decision.shouldRetry()) {
                retry(event, token, now);
            }
        } catch (PipelineDisabledException | PipelineDagDisabledException | PipelineFormatUnsupportedException _) {
            skip(event, token, "CHAIN_DISABLED", now);
        } catch (PipelineNotFoundException _) {
            skip(event, token, "PIPELINE_NOT_FOUND", now);
        } catch (PipelineConditionInvalidException | StageRefInvalidException _) {
            skip(event, token, "CHAIN_PAYLOAD_INVALID", now);
        } catch (PipelineConflictException _) {
            skip(event, token, "DOWNSTREAM_ACTIVE", now);
        } catch (DataAccessException | IllegalStateException failure) {
            LOG.warn("pipeline chain dispatch failed event={} attempt={}", event.id(), event.attempts() + 1, failure);
            retry(event, token, now);
        }
    }

    /** The tenant the downstream run lives in, plus a grant blocker reason when the edge may not fire. */
    public static final String GRANT_EXPIRE = "pipeline.grant.expire";

    private PipelineChainDispatchPlanner.ResolvedEdge resolveEdge(
            PipelineChainEvent event, PipelineChainTrigger chain, Instant now) {
        if (chain.grantId() == null) {
            return new PipelineChainDispatchPlanner.ResolvedEdge(event.tenantId(), null);
        }
        PipelineGrant outbound = grants.find(event.tenantId(), chain.grantId()).orElse(null);
        PipelineGrant inbound = outbound == null
                ? null
                : grants.find(outbound.counterpartyTenantId(), chain.grantId()).orElse(null);
        String blocker = PipelineGrantValidator.triggerBlocker(
                        outbound,
                        inbound,
                        event.tenantId(),
                        event.upstreamDefinitionId(),
                        event.downstreamDefinitionId(),
                        now)
                .orElse(null);
        if (blocker != null) {
            if ("GRANT_EXPIRED".equals(blocker) && outbound != null && inbound != null) {
                audit.append(AuditEvent.of(
                        com.lightningpom.core.TenantId.parse(outbound.tenantId().toString()),
                        "system:pipeline-chain",
                        GRANT_EXPIRE,
                        AuditTargets.PIPELINE_GRANT + outbound.id(),
                        AuditDetails.of(
                                "grantId", outbound.id().toString(),
                                "runId", event.upstreamRunId().toString(),
                                "outcome", "expired"),
                        now));
                audit.append(AuditEvent.of(
                        com.lightningpom.core.TenantId.parse(inbound.tenantId().toString()),
                        "system:pipeline-chain",
                        GRANT_EXPIRE,
                        AuditTargets.PIPELINE_GRANT + inbound.id(),
                        AuditDetails.of(
                                "grantId", inbound.id().toString(),
                                "runId", event.upstreamRunId().toString(),
                                "outcome", "expired"),
                        now));
            }
            return new PipelineChainDispatchPlanner.ResolvedEdge(event.tenantId(), blocker);
        }
        return new PipelineChainDispatchPlanner.ResolvedEdge(outbound.counterpartyTenantId(), null);
    }

    private PipelineChainDispatchPlanner.Decision markStarted(
            PipelineChainEvent event, String token, UUID downstreamRunId, Instant now) {
        boolean updated = chains.startEvent(event.tenantId(), event.id(), token, downstreamRunId, now);
        if (!updated) {
            return PipelineChainDispatchPlanner.Decision.retry();
        }
        audit.append(AuditEvent.of(
                com.lightningpom.core.TenantId.parse(event.tenantId().toString()),
                "system:pipeline-chain",
                DISPATCH,
                AuditTargets.PIPELINE_CHAIN_EVENT + event.id(),
                AuditDetails.of(
                        "chainId", event.chainTriggerId().toString(),
                        "runId", event.upstreamRunId().toString(),
                        "pipelineRunId", downstreamRunId.toString(),
                        "status", "STARTED"),
                now));
        return PipelineChainDispatchPlanner.Decision.started(downstreamRunId);
    }

    private void skip(PipelineChainEvent event, String token, String reason, Instant now) {
        boolean updated = unitOfWork.run(() -> {
            boolean changed = chains.skipEvent(event.tenantId(), event.id(), token, reason, now);
            if (changed) {
                audit.append(AuditEvent.of(
                        com.lightningpom.core.TenantId.parse(event.tenantId().toString()),
                        "system:pipeline-chain",
                        SKIP,
                        AuditTargets.PIPELINE_CHAIN_EVENT + event.id(),
                        AuditDetails.of(
                                "chainId",
                                event.chainTriggerId().toString(),
                                "runId",
                                event.upstreamRunId().toString(),
                                "reason",
                                reason,
                                "status",
                                "SKIPPED"),
                        now));
            }
            return changed;
        });
        if (updated) {
            metrics.chainEvent(PipelineChainEvent.State.SKIPPED, reason);
        }
    }

    private void retry(PipelineChainEvent event, String token, Instant now) {
        int attempts = event.attempts() + 1;
        if (attempts >= MAX_ATTEMPTS) {
            boolean failed = unitOfWork.run(() -> {
                boolean changed = chains.failEvent(event.tenantId(), event.id(), token, "DISPATCH_FAILED", now);
                if (changed) {
                    audit.append(AuditEvent.of(
                            com.lightningpom.core.TenantId.parse(
                                    event.tenantId().toString()),
                            "system:pipeline-chain",
                            FAIL,
                            AuditTargets.PIPELINE_CHAIN_EVENT + event.id(),
                            AuditDetails.of(
                                    "chainId",
                                    event.chainTriggerId().toString(),
                                    "runId",
                                    event.upstreamRunId().toString(),
                                    "reason",
                                    "DISPATCH_FAILED",
                                    "attempt",
                                    attempts),
                            now));
                }
                return changed;
            });
            if (failed) {
                metrics.chainEvent(PipelineChainEvent.State.FAILED, "DISPATCH_FAILED");
            }
            return;
        }
        long delaySeconds = Math.min(300L, 1L << Math.min(attempts - 1, 8));
        chains.retryEvent(event.tenantId(), event.id(), token, attempts, now.plusSeconds(delaySeconds), now);
    }

    private static String idempotencyKey(PipelineChainEvent event) {
        return "chain:" + event.id();
    }
}
