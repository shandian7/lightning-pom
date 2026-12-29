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
import com.lightningpom.pipeline.core.pipeline.ApprovalNotPendingException;
import com.lightningpom.pipeline.core.pipeline.PipelineApproval;
import com.lightningpom.pipeline.core.pipeline.PipelineApprovalStore;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunQueries;
import com.lightningpom.pipeline.core.pipeline.PipelineStageQueries;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.usecase.DecidePipelineApprovalUseCase;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** One reconciliation pass of {@link PipelineReconciler}: lease expiry, approval expiry, watchdogs and cancel acks. */
final class PipelineReconcileSweep {

    @FunctionalInterface
    interface RunAt {
        void apply(PipelineRun run, Instant now);
    }

    private final PipelineRunQueries runs;
    private final PipelineStageQueries stages;
    private final PipelineApprovalStore approvals;
    private final DecidePipelineApprovalUseCase approvalDecisions;
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(PipelineReconcileSweep.class);

    private final Clock clock;
    private final Set<java.util.UUID> recoveredRuns;
    private final PipelineCancellationDispatcher cancellations;
    private final StageActivityRegistry stageActivities;
    private final Duration unreportedAfter;
    private final AuditSink audit;

    @FunctionalInterface
    interface AuditSink {
        void record(StageActivityRegistry.UnreportedAgent missing, Instant now);
    }

    @SuppressWarnings("PMD.ExcessiveParameterList")
    PipelineReconcileSweep(
            PipelineRunQueries runs,
            PipelineStageQueries stages,
            PipelineApprovalStore approvals,
            DecidePipelineApprovalUseCase approvalDecisions,
            Clock clock,
            Set<java.util.UUID> recoveredRuns,
            PipelineCancellationDispatcher cancellations,
            StageActivityRegistry stageActivities,
            Duration unreportedAfter,
            AuditSink audit) {
        this.runs = runs;
        this.stages = stages;
        this.approvals = approvals;
        this.approvalDecisions = approvalDecisions;
        this.clock = clock;
        this.recoveredRuns = recoveredRuns;
        this.cancellations = cancellations;
        this.stageActivities = stageActivities;
        this.unreportedAfter = unreportedAfter;
        this.audit = audit;
    }

    void sweep(RunAt recover, RunAt cancelTimedOut, RunAt convergeRecoveredCancel, PipelineWatchdog watchdog) {
        Instant now = clock.instant();
        Set<java.util.UUID> active = reconcileActiveRuns(recover, cancelTimedOut, convergeRecoveredCancel, now);
        recoveredRuns.retainAll(active);
        expireDueApprovals(now);
        watchDueStages(now, watchdog);
        dispatchCancelAcks();
        auditUnreportedAgents(now);
    }

    /**
     * Reclaims expired leases and advances the cancel handshake. The returned ids are this pass's active runs,
     * so the caller can forget cancel states for runs that no longer exist.
     */
    private Set<java.util.UUID> reconcileActiveRuns(
            RunAt recover, RunAt cancelTimedOut, RunAt convergeRecoveredCancel, Instant now) {
        Set<java.util.UUID> active = new HashSet<>();
        long cursor = 0;
        java.util.UUID cursorId = null;
        while (true) {
            List<PipelineRun> page = runs.activeRuns(cursor, cursorId, 200);
            if (page.isEmpty()) {
                break;
            }
            for (PipelineRun run : page) {
                reconcileOneRun(run, now, recover, cancelTimedOut, convergeRecoveredCancel, active);
            }
            if (page.size() < 200) {
                break;
            }
            PipelineRun last = page.getLast();
            cursor = last.createdAt().toEpochMilli();
            cursorId = last.id();
        }
        return active;
    }

    /** Applies this pass's one-run transitions in priority order: lease expiry, then cancel timeout, then ack. */
    private void reconcileOneRun(
            PipelineRun run,
            Instant now,
            RunAt recover,
            RunAt cancelTimedOut,
            RunAt convergeRecoveredCancel,
            Set<java.util.UUID> active) {
        active.add(run.id());
        if (run.leaseExpiresAt() != null && now.isAfter(run.leaseExpiresAt())) {
            recover.apply(run, now);
        } else if (run.cancelRequestedAt() != null
                && run.cancelDeadlineAt() != null
                && !now.isBefore(run.cancelDeadlineAt())) {
            cancelTimedOut.apply(run, now);
        } else if (run.cancelRequestedAt() != null && recoveredRuns.contains(run.id())) {
            convergeRecoveredCancel.apply(run, now);
        }
    }

    private void expireDueApprovals(Instant now) {
        for (PipelineApproval approval : approvals.due(now, 200)) {
            try {
                approvalDecisions.expire(TenantId.parse(approval.tenantId().toString()), approval.stageRunId(), now);
            } catch (ApprovalNotPendingException alreadyDecided) {
                LOG.debug("pipeline approval expired concurrently {}", approval.stageRunId(), alreadyDecided);
            }
        }
    }

    private void watchDueStages(Instant now, PipelineWatchdog watchdog) {
        for (PipelineStageRun stage : stages.dueStages(now)) {
            PipelineRun run = runs.findRun(stage.tenantId(), stage.runId()).orElse(null);
            if (run == null || run.isTerminal()) {
                continue;
            }
            if (run.cancelRequestedAt() != null) {
                continue;
            }
            watchdog.watchdog(run, stage, now);
        }
    }

    private void dispatchCancelAcks() {
        for (PipelineRun run : runs.runsAwaitingCancelAck()) {
            cancellations.dispatch(run);
        }
    }

    private void auditUnreportedAgents(Instant now) {
        for (StageActivityRegistry.UnreportedAgent missing : stageActivities.claimUnreported(now, unreportedAfter)) {
            audit.record(missing, now);
        }
    }
}
