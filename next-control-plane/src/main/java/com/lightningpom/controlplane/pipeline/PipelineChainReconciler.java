package com.lightningpom.controlplane.pipeline;

import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.pipeline.PipelineChainEvent;
import com.lightningpom.core.pipeline.PipelineChainInvalidException;
import com.lightningpom.core.pipeline.PipelineChainStore;
import com.lightningpom.core.pipeline.PipelineChainTrigger;
import com.lightningpom.core.pipeline.PipelineChainValidator;
import com.lightningpom.core.pipeline.PipelineConditionInvalidException;
import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.core.pipeline.PipelineDagDisabledException;
import com.lightningpom.core.pipeline.PipelineDefinition;
import com.lightningpom.core.pipeline.PipelineDefinitionRevisionStore;
import com.lightningpom.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.core.pipeline.PipelineDisabledException;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineFormatUnsupportedException;
import com.lightningpom.core.pipeline.PipelineIdempotencyConflictException;
import com.lightningpom.core.pipeline.PipelineJson;
import com.lightningpom.core.pipeline.PipelineLimitExceededException;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineRun;
import com.lightningpom.core.pipeline.PipelineStartResult;
import com.lightningpom.core.pipeline.PipelineStore;
import com.lightningpom.core.pipeline.StageRefInvalidException;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.usecase.RunPipelineUseCase;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Claims durable chain events and starts at most one idempotent downstream run per event. */
@Component
@ConditionalOnProperty(name = "lightningpom.pipeline.enabled", havingValue = "true", matchIfMissing = true)
public class PipelineChainReconciler {

    public static final String DISPATCH = "pipeline.chain.dispatch";
    public static final String SKIP = "pipeline.chain.skip";
    public static final String FAIL = "pipeline.chain.fail";

    private static final Logger LOG = LoggerFactory.getLogger(PipelineChainReconciler.class);
    private static final int SCAN_LIMIT = 200;
    private static final int MAX_ATTEMPTS = 8;
    private static final int MAX_QUEUED_RUNS = 100;

    private final PipelineChainStore chains;
    private final PipelineStore runs;
    private final PipelineDefinitionRevisionStore revisions;
    private final RunPipelineUseCase startRuns;
    private final PipelineFeatures features;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final PipelineMetrics metrics;
    private final Clock clock;
    private final Duration claimLease;
    private final Duration retention;
    private final boolean deliveryFailureAffectsRun;

    public PipelineChainReconciler(
            PipelineChainStore chains,
            PipelineStore runs,
            PipelineDefinitionRevisionStore revisions,
            RunPipelineUseCase startRuns,
            PipelineFeatures features,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            PipelineMetrics metrics,
            Clock clock,
            @Value("${lightningpom.pipeline.chain-claim-seconds:60}") Duration claimLease,
            @Value("${lightningpom.pipeline.chain-retention-days:30}") Duration retention,
            @Value("${lightningpom.pipeline.notify.delivery-failure-affects-run:false}")
                    boolean deliveryFailureAffectsRun) {
        this.chains = chains;
        this.runs = runs;
        this.revisions = revisions;
        this.startRuns = startRuns;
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
        this.deliveryFailureAffectsRun = deliveryFailureAffectsRun;
    }

    @Scheduled(fixedDelayString = "${lightningpom.pipeline.chain-dispatch-millis:5000}")
    public void scan() {
        dispatchDue(clock.instant());
    }

    @Scheduled(fixedDelayString = "${lightningpom.pipeline.chain-retention-scan-millis:86400000}")
    public void cleanup() {
        if (features.chains()) {
            chains.deleteEventsBefore(clock.instant().minus(retention));
        }
    }

    public void dispatchDue(Instant now) {
        if (!features.chains()) {
            return;
        }
        for (PipelineChainEvent event : chains.dueEvents(now, SCAN_LIMIT)) {
            String token = UUID.randomUUID().toString();
            if (chains.claimEvent(event.tenantId(), event.id(), token, now.plus(claimLease), now)) {
                process(event, token, now);
            }
        }
    }

    private void process(PipelineChainEvent event, String token, Instant now) {
        String idempotencyKey = idempotencyKey(event);
        PipelineRun existing = runs.findRunByIdempotency(
                        event.tenantId(), event.downstreamDefinitionId(), idempotencyKey)
                .orElse(null);
        if (existing != null) {
            markStarted(event, token, existing.id(), now);
            return;
        }
        PipelineChainTrigger declared =
                chains.find(event.tenantId(), event.chainTriggerId()).orElse(null);
        if (declared == null || !declared.enabled() || declared.grantId() != null) {
            skip(event, token, declared == null || !declared.enabled() ? "CHAIN_DISABLED" : "GRANT_REQUIRED", now);
            return;
        }
        if (!declared.onStatus().matches(event.upstreamStatus())
                || !declared.downstreamDefinitionId().equals(event.downstreamDefinitionId())) {
            skip(event, token, "CHAIN_STATUS_CHANGED", now);
            return;
        }
        if (!now.isBefore(event.createdAt().plusSeconds(declared.queueTtlSeconds()))) {
            skip(event, token, "CHAIN_STALE", now);
            return;
        }
        try {
            Decision decision = unitOfWork.run(() -> dispatch(event, token, idempotencyKey, now));
            if (decision.state() == PipelineChainEvent.State.STARTED) {
                metrics.chainEvent(decision.state(), null);
            } else if (decision.state() == PipelineChainEvent.State.SKIPPED) {
                skip(event, token, decision.reason(), now);
            } else if (decision.shouldRetry()) {
                retry(event, token, now);
            }
        } catch (PipelineDisabledException
                | PipelineDagDisabledException
                | PipelineFormatUnsupportedException disabled) {
            skip(event, token, "CHAIN_DISABLED", now);
        } catch (PipelineNotFoundException missing) {
            skip(event, token, "PIPELINE_NOT_FOUND", now);
        } catch (PipelineConditionInvalidException | StageRefInvalidException invalid) {
            skip(event, token, "CHAIN_PAYLOAD_INVALID", now);
        } catch (PipelineConflictException conflict) {
            skip(event, token, "DOWNSTREAM_ACTIVE", now);
        } catch (DataAccessException | IllegalStateException failure) {
            LOG.warn("pipeline chain dispatch failed event={} attempt={}", event.id(), event.attempts() + 1, failure);
            retry(event, token, now);
        }
    }

    private Decision dispatch(PipelineChainEvent event, String token, String idempotencyKey, Instant now) {
        if (!chains.lockDownstream(event.tenantId(), event.downstreamDefinitionId())) {
            return Decision.skip("PIPELINE_NOT_FOUND");
        }
        PipelineChainTrigger chain =
                chains.find(event.tenantId(), event.chainTriggerId()).orElse(null);
        if (chain == null || !chain.enabled() || chain.grantId() != null) {
            return Decision.skip(chain == null || !chain.enabled() ? "CHAIN_DISABLED" : "GRANT_REQUIRED");
        }
        if (!chain.onStatus().matches(event.upstreamStatus())
                || !chain.downstreamDefinitionId().equals(event.downstreamDefinitionId())) {
            return Decision.skip("CHAIN_STATUS_CHANGED");
        }
        if (!now.isBefore(event.createdAt().plusSeconds(chain.queueTtlSeconds()))) {
            return Decision.skip("CHAIN_STALE");
        }
        PipelineRun existing = runs.findRunByIdempotency(
                        event.tenantId(), event.downstreamDefinitionId(), idempotencyKey)
                .orElse(null);
        if (existing != null) {
            return markStarted(event, token, existing.id(), now);
        }
        PipelineRun upstream =
                runs.findRun(event.tenantId(), event.upstreamRunId()).orElse(null);
        PipelineDefinition downstream = runs.findDefinition(event.tenantId(), event.downstreamDefinitionId())
                .orElse(null);
        if (upstream == null || downstream == null) {
            return Decision.skip("PIPELINE_NOT_FOUND");
        }
        if (!upstream.isTerminal() || !chain.onStatus().matches(upstream.status())) {
            return Decision.skip("CHAIN_STATUS_CHANGED");
        }
        if (!downstream.enabled()) {
            return Decision.skip("PIPELINE_DISABLED");
        }
        if (upstream.execution().chainDepth() + 1 > PipelineChainValidator.MAX_CHAIN_DEPTH) {
            return Decision.skip("CHAIN_DEPTH_EXCEEDED");
        }
        if (lineageContains(upstream, downstream.id())) {
            return Decision.skip("CHAIN_CYCLE");
        }
        PipelineDefinitionSnapshot upstreamSnapshot = PipelineChainPayloads.snapshot(upstream);
        Map<String, Object> context = PipelineChainPayloads.context(upstream, now);
        if (upstreamSnapshot == null || context == null) {
            return Decision.skip("CHAIN_PAYLOAD_INVALID");
        }
        List<com.lightningpom.core.pipeline.PipelineOutput> outputs = upstreamSnapshot.stages().stream()
                .flatMap(stage -> stage.orchestration().outputs().stream())
                .toList();
        final Map<String, Object> parameters;
        final PipelineDefinitionSnapshot downstreamSnapshot;
        try {
            downstreamSnapshot = chain.downstreamDefinitionVersion() == null
                    ? PipelineDefinitionSnapshot.of(downstream, deliveryFailureAffectsRun)
                    : revisions
                            .findSnapshot(event.tenantId(), downstream.id(), chain.downstreamDefinitionVersion())
                            .orElse(null);
            if (downstreamSnapshot == null) {
                return Decision.skip("PIPELINE_NOT_FOUND");
            }
        } catch (IllegalStateException invalid) {
            return Decision.skip("PIPELINE_NOT_FOUND");
        }
        try {
            features.requireDefinition(downstreamSnapshot.options().formatVersion());
        } catch (PipelineDagDisabledException | PipelineFormatUnsupportedException disabled) {
            return Decision.skip("CHAIN_DISABLED");
        }
        try {
            if (!PipelineChainValidator.whenMatches(
                    chain, upstreamSnapshot.options().parameters(), outputs, context)) {
                return Decision.skip("CHAIN_STATUS_CHANGED");
            }
            parameters = PipelineChainValidator.resolveMapping(
                    chain,
                    upstreamSnapshot.options().parameters(),
                    downstreamSnapshot.options(),
                    downstream.id(),
                    context);
        } catch (PipelineConditionInvalidException
                | PipelineChainInvalidException
                | PipelineLimitExceededException invalid) {
            return Decision.skip("CHAIN_PAYLOAD_INVALID");
        }
        boolean busy = runs.activeRun(event.tenantId(), downstream.id()).isPresent()
                || chains.queuedRunCount(event.tenantId(), downstream.id()) > 0;
        if (busy && chain.onBusy() == PipelineChainTrigger.OnBusy.SKIP) {
            return Decision.skip("DOWNSTREAM_ACTIVE");
        }
        if (chains.queuedRunCount(event.tenantId(), downstream.id()) >= MAX_QUEUED_RUNS) {
            return Decision.skip("QUEUE_FULL");
        }
        if (busy && downstreamSnapshot.options().formatVersion() == 1) {
            if (chains.queuedEventCount(event.tenantId(), downstream.id()) >= MAX_QUEUED_RUNS) {
                return Decision.skip("QUEUE_FULL");
            }
            return chains.deferEvent(event.tenantId(), event.id(), token, now.plusSeconds(5), now)
                    ? Decision.deferred()
                    : Decision.retry();
        }
        try {
            PipelineStartResult started = startRuns.startChain(
                    com.lightningpom.core.TenantId.parse(event.tenantId().toString()),
                    downstream.id(),
                    downstreamSnapshot,
                    PipelineJson.writeSnapshot(downstreamSnapshot),
                    parameters,
                    5,
                    idempotencyKey,
                    chain.id(),
                    upstream.id(),
                    upstream.execution().rootRunId(),
                    upstream.execution().chainDepth(),
                    chain.queueTtlSeconds(),
                    now);
            return markStarted(event, token, started.run().id(), now);
        } catch (PipelineConflictException conflict) {
            PipelineRun replayed = runs.findRunByIdempotency(event.tenantId(), downstream.id(), idempotencyKey)
                    .orElse(null);
            if (replayed != null) {
                return markStarted(event, token, replayed.id(), now);
            }
            if (chain.onBusy() == PipelineChainTrigger.OnBusy.QUEUE) {
                if (downstreamSnapshot.options().formatVersion() == 1) {
                    return chains.deferEvent(event.tenantId(), event.id(), token, now.plusSeconds(5), now)
                            ? Decision.deferred()
                            : Decision.retry();
                }
                return Decision.retry();
            }
            return Decision.skip("DOWNSTREAM_ACTIVE");
        } catch (PipelineConditionInvalidException
                | PipelineChainInvalidException
                | PipelineLimitExceededException
                | PipelineIdempotencyConflictException
                | StageRefInvalidException invalid) {
            return Decision.skip("CHAIN_PAYLOAD_INVALID");
        }
    }

    private Decision markStarted(PipelineChainEvent event, String token, UUID downstreamRunId, Instant now) {
        boolean updated = chains.startEvent(event.tenantId(), event.id(), token, downstreamRunId, now);
        if (!updated) {
            return Decision.retry();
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
        return Decision.started(downstreamRunId);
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

    private static String idempotencyKey(PipelineChainEvent event) {
        return "chain:" + event.id();
    }

    private record Decision(PipelineChainEvent.State state, String reason, UUID downstreamRunId, boolean shouldRetry) {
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
}
