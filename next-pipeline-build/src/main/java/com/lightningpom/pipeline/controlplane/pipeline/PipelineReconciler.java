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
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.pipeline.core.pipeline.PipelineApprovalStore;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.pipeline.core.usecase.DecidePipelineApprovalUseCase;
import com.lightningpom.pipeline.core.usecase.RunPipelineUseCase;
import com.lightningpom.platform.controlplane.config.StartupPhases;
import com.lightningpom.protocol.StageActivity;
import com.lightningpom.protocol.StageActivityAck;
import com.lightningpom.protocol.StageActivityEntry;
import com.lightningpom.protocol.StageActivityKind;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** Startup and periodic convergence for stale leases, stage watchdogs, cancellation deadlines and log retention. */
@Component
@ConditionalOnProperty(name = "lightningpom.pipeline.enabled", havingValue = "true", matchIfMissing = true)
@Order(StartupPhases.PIPELINE)
public class PipelineReconciler implements ApplicationRunner {

    private static final Logger LOG = LoggerFactory.getLogger(PipelineReconciler.class);

    public static final String AGENT_UNREPORTED = "pipeline.agent.unreported";

    private final PipelineStore store;
    private final UnitOfWork unitOfWork;
    private final AuditRecorder audit;
    private final PipelineCancellationDispatcher cancellations;
    private final PipelineMetrics metrics;
    private final StageActivityRegistry stageActivities;
    private final Clock clock;
    private final PipelineWatchdog watchdog;
    private final PipelineReconcileSweep sweep;
    private final Duration unreportedAfter;
    private final String instanceId;
    private final Duration lease;
    private final Duration cancelAckTimeout;
    private final int retentionDays;
    private final ObjectMapper mapper = new ObjectMapper();
    /** Runs this instance took over and is waiting to close once their exit acknowledgements arrive. */
    private final Set<UUID> recoveredRuns = ConcurrentHashMap.newKeySet();

    private PipelineChainOutbox chainOutbox;

    public PipelineReconciler(
            PipelineStore store,
            PipelineApprovalStore approvals,
            DecidePipelineApprovalUseCase approvalDecisions,
            UnitOfWork unitOfWork,
            AuditRecorder audit,
            PipelineCancellationDispatcher cancellations,
            PipelineMetrics metrics,
            StageActivityRegistry stageActivities,
            Clock clock,
            @Value("${lightningpom.pipeline.instance-id:${random.uuid}}") String instanceId,
            @Value("${lightningpom.pipeline.lease-seconds:90}") Duration lease,
            @Value("${lightningpom.pipeline.log.retention-days:30}") int retentionDays,
            @Value("${lightningpom.pipeline.cancel-ack-timeout-seconds:60}") Duration cancelAckTimeout,
            @Value("${lightningpom.agent.heartbeat-interval-millis:15000}") long heartbeatIntervalMillis) {
        this.store = store;
        this.unitOfWork = unitOfWork;
        this.audit = audit;
        this.cancellations = cancellations;
        this.metrics = metrics;
        this.stageActivities = stageActivities;
        this.clock = clock;
        this.unreportedAfter = heartbeatIntervalMillis <= 0 || heartbeatIntervalMillis > Long.MAX_VALUE / 2
                ? Duration.ofSeconds(30)
                : Duration.ofMillis(heartbeatIntervalMillis).multipliedBy(2);
        this.instanceId = instanceId;
        this.lease = lease == null || lease.isNegative() || lease.isZero() ? Duration.ofSeconds(90) : lease;
        this.cancelAckTimeout = cancelAckTimeout == null || cancelAckTimeout.isNegative() || cancelAckTimeout.isZero()
                ? Duration.ofSeconds(60)
                : cancelAckTimeout;
        this.retentionDays = retentionDays <= 0 ? 30 : retentionDays;
        this.watchdog = new PipelineWatchdog(store, store, store, clock, this.lease, cancellations, mapper);
        this.sweep = new PipelineReconcileSweep(
                store,
                store,
                approvals,
                approvalDecisions,
                clock,
                recoveredRuns,
                cancellations,
                stageActivities,
                unreportedAfter,
                (missing, at) -> unitOfWork.run(() -> audit.append(AuditEvent.of(
                        missing.tenantId(),
                        "system:pipeline-reconciler",
                        AGENT_UNREPORTED,
                        AuditTargets.AGENT + missing.agentId(),
                        AuditDetails.of(
                                "agentId",
                                missing.agentId().toString(),
                                "outcome",
                                "UNREPORTED",
                                "count",
                                2,
                                "millis",
                                unreportedAfter.toMillis(),
                                "reason",
                                "two consecutive heartbeat reports missing"),
                        at))));
    }

    @Autowired(required = false)
    void configureChains(PipelineChainOutbox chainOutbox) {
        this.chainOutbox = chainOutbox;
    }

    @Override
    public void run(ApplicationArguments args) {
        reconcile();
    }

    @Scheduled(fixedDelayString = "${lightningpom.pipeline.reconcile-interval:30s}")
    public void reconcile() {
        PermissionContext.legacyEntry("scheduler.pipelineReconciler.reconcile", this::reconcileBody);
    }

    private void reconcileBody() {
        try {
            reconcileSweep();
        } catch (DataAccessException failure) {
            metrics.schedulerFailed(failure.getClass().getSimpleName());
            LOG.warn("pipeline reconciliation pass failed", failure);
        }
    }

    private void reconcileSweep() {
        sweep.sweep(this::recover, this::cancelTimedOut, this::convergeRecoveredCancel, watchdog);
    }

    /** 重连时立即重发该 agent 尚未确认的取消帧，不等待下一轮周期扫描。 */
    public void reconcileAgent(AgentRecord agent) {
        for (PipelineRun run : store.runsAwaitingCancelAckForAgent(
                agent.tenant().value(), agent.id().value())) {
            cancellations.dispatch(run);
        }
    }

    /** The machine's half of the reconnect reconciliation. */
    public StageActivityAck reconcileActivity(AgentRecord agent, StageActivity activity) {
        UUID tenantId = agent.tenant().value();
        List<String> stopped = new ArrayList<>();
        int confirmed = 0;
        Instant now = clock.instant();
        stageActivities.record(agent, now);
        for (StageActivityEntry entry : activity.stages()) {
            PipelineStageRun stage = resolve(tenantId, entry);
            if (stage == null) {
                continue;
            }
            confirmed++;
            PipelineRun run = store.findRun(tenantId, stage.runId()).orElse(null);
            if (run == null || !run.isTerminal()) {
                // The platform still owns this run and its own reconciler is the right actor for it.
                continue;
            }
            String token = cancellations.stopReported(run, stage);
            if (token != null) {
                stopped.add(stage.id().toString());
                unitOfWork.run(() -> audit.append(AuditEvent.of(
                        TenantId.parse(tenantId.toString()),
                        "agent:" + agent.id(),
                        RunPipelineUseCase.CANCEL,
                        AuditTargets.PIPELINE_RUN + run.id(),
                        AuditDetails.of(
                                "runId", run.id().toString(),
                                "stageRunId", stage.id().toString(),
                                "attempt", stage.attempt(),
                                "outcome", "STAGE_REPORTED_RUNNING"),
                        now)));
            }
        }
        return new StageActivityAck(
                activity.activityId(),
                activity.stages().size(),
                confirmed,
                activity.stages().isEmpty(),
                stopped);
    }

    private PipelineStageRun resolve(UUID tenantId, StageActivityEntry entry) {
        if (entry.kind() == StageActivityKind.BUILD) {
            UUID buildRunId;
            try {
                buildRunId = UUID.fromString(entry.targetId());
            } catch (IllegalArgumentException _) {
                return null;
            }
            return store.findStageByBuildRun(tenantId, buildRunId).orElse(null);
        }
        return store.findStageByCommandId(tenantId, entry.targetId()).orElse(null);
    }

    @Scheduled(cron = "${lightningpom.pipeline.log.cleanup-cron:0 0 3 * * *}")
    public void collectLogs() {
        PermissionContext.legacyEntry("scheduler.pipelineReconciler.collectLogs", this::collectLogsBody);
    }

    private void collectLogsBody() {
        try {
            store.collectLogs(clock.instant().minus(Duration.ofDays(retentionDays)));
        } catch (DataAccessException failure) {
            metrics.schedulerFailed(failure.getClass().getSimpleName());
            LOG.warn("pipeline log cleanup pass failed", failure);
        }
    }

    /**
     * Takes over a stale lease and asks the old holder to stop, without writing a verdict yet. The run waits
     * in {@code CANCELLING} for a {@code STAGE_EXIT_ACK} from every running stage; a clean answer closes it as
     * {@code CANCELLED}, and a deadline that passes without one is closed by {@link #cancelTimedOut}.
     */
    private void recover(PipelineRun run, Instant now) {
        Instant cancelDeadline = now.plus(cancelAckTimeout);
        PipelineRun recovered = unitOfWork.run(() -> {
            // The lease has to outlive the acknowledgement window, or the next tick would take the same run
            // over again and reset the deadline before the machine has a chance to answer.
            if (!store.recoverRun(
                    run.tenantId(), run.id(), run.fencingToken(), instanceId, cancelDeadline.plus(lease), now)) {
                return null;
            }
            store.requestRunCancel(run.tenantId(), run.id(), cancelDeadline, now);
            watchdog.recoverStages(run, now);
            audit.append(AuditEvent.of(
                    TenantId.parse(run.tenantId().toString()),
                    run.triggeredBy(),
                    RunPipelineUseCase.CANCEL,
                    AuditTargets.PIPELINE_RUN + run.id(),
                    AuditDetails.of("runId", run.id().toString(), "runNo", run.runNo(), "outcome", "STALE_LEASE"),
                    now));
            return store.findRun(run.tenantId(), run.id()).orElseThrow();
        });
        if (recovered == null) {
            return;
        }
        recoveredRuns.add(recovered.id());
        cancellations.dispatch(recovered);
        metrics.leaseRecovered();
    }

    /** Closes a recovered run whose stage rows have all answered (or had no process to answer). */
    private void convergeRecoveredCancel(PipelineRun run, Instant now) {
        List<PipelineStageRun> stages = store.stages(run.tenantId(), run.id());
        if (stages.stream().anyMatch(stage -> !stage.isTerminal())) {
            return;
        }
        boolean failedBeforeCancel = stages.stream().anyMatch(stage -> stage.status() == PipelineStageStatus.FAILED);
        PipelineWatchdog.CancelVerdict verdict = PipelineWatchdog.verdict(stages, failedBeforeCancel);
        PipelineRunStatus status = verdict.status();
        String errorCode = verdict.errorCode();
        String errorMessage = verdict.errorMessage();
        unitOfWork.run(() -> {
            if (closeRun(run, status, errorCode, errorMessage, now)) {
                recoveredRuns.remove(run.id());
            }
            return null;
        });
    }

    /**
     * Writes the terminal verdict, enqueues a chain event and records the audit line. Returns false when the
     * run moved on under another fencing token, which a peer executor may do for a cancellation it owns.
     */
    private boolean closeRun(
            PipelineRun run, PipelineRunStatus status, String errorCode, String errorMessage, Instant now) {
        if (!store.finishRun(run.tenantId(), run.id(), run.fencingToken(), status, errorCode, errorMessage, now)) {
            return false;
        }
        if (chainOutbox != null) {
            chainOutbox.enqueue(run.tenantId(), run.id(), now);
        }
        audit.append(AuditEvent.of(
                TenantId.parse(run.tenantId().toString()),
                run.triggeredBy(),
                RunPipelineUseCase.CANCEL,
                AuditTargets.PIPELINE_RUN + run.id(),
                AuditDetails.of(
                        "runId", run.id().toString(),
                        "runNo", run.runNo(),
                        "outcome", status.name(),
                        "code", errorCode),
                now));
        return true;
    }

    private void cancelTimedOut(PipelineRun run, Instant now) {
        PipelineRun timedOut = unitOfWork.run(() -> {
            boolean failedBeforeCancel = store.stages(run.tenantId(), run.id()).stream()
                    .anyMatch(stage -> stage.status() == PipelineStageStatus.FAILED);
            for (PipelineStageRun stage : store.stages(run.tenantId(), run.id())) {
                if (stage.status() == PipelineStageStatus.RUNNING) {
                    store.finishStage(
                            run.tenantId(),
                            run.id(),
                            stage.id(),
                            run.fencingToken(),
                            PipelineStageStatus.ABNORMAL,
                            "CANCEL_TIMEOUT",
                            "no clean exit acknowledgement arrived",
                            null,
                            now);
                } else if (stage.status() == PipelineStageStatus.QUEUED) {
                    store.finishStage(
                            run.tenantId(),
                            run.id(),
                            stage.id(),
                            run.fencingToken(),
                            PipelineStageStatus.CANCELLED,
                            null,
                            null,
                            "CANCELLED_BEFORE_START",
                            now);
                }
            }
            List<PipelineStageRun> stages = store.stages(run.tenantId(), run.id());
            PipelineWatchdog.CancelVerdict verdict = PipelineWatchdog.verdictTimeout(stages, failedBeforeCancel);
            PipelineRunStatus status = verdict.status();
            String errorCode = verdict.errorCode();
            String errorMessage = verdict.errorMessage();
            if (!closeRun(run, status, errorCode, errorMessage, now)) {
                throw new IllegalStateException("timed-out pipeline run could not be closed");
            }
            return store.findRun(run.tenantId(), run.id()).orElseThrow();
        });
        recoveredRuns.remove(run.id());
        cancellations.dispatch(timedOut);
        metrics.cancelAckTimedOut();
    }
}
