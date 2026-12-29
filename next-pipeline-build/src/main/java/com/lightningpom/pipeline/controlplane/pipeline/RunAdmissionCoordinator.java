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

import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.pipeline.core.pipeline.PipelineAdmissionStore;
import com.lightningpom.pipeline.core.pipeline.PipelineQueueItem;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * The queued half of an executor tick: queue expiry, concurrency-policy admission, queue-item claim and
 * lease claim. Extracted from {@code PipelineExecutor.driveRunLocked} so the tick reads as one branch per
 * run state and the admission transaction has one owner.
 *
 * <p>Behaviour is unchanged: the same locking (`lockAdmission` inside the unit of work), the same ordering
 * (expiry, lease lapse, claim/admit) and the same audit actions and metrics.
 */
final class RunAdmissionCoordinator {

    private final PipelineStore store;
    private final UnitOfWork unitOfWork;
    private final PipelineLeaseManager leases;
    private final PipelineStagePlanner planner;
    private final PipelineRunFinalizer finalizer;
    private final PipelineMetrics metrics;
    private final Supplier<PipelineAdmissionStore> admission;

    RunAdmissionCoordinator(
            PipelineStore store,
            UnitOfWork unitOfWork,
            PipelineLeaseManager leases,
            PipelineStagePlanner planner,
            PipelineRunFinalizer finalizer,
            PipelineMetrics metrics,
            Supplier<PipelineAdmissionStore> admission) {
        this.store = store;
        this.unitOfWork = unitOfWork;
        this.leases = leases;
        this.planner = planner;
        this.finalizer = finalizer;
        this.metrics = metrics;
        this.admission = admission;
    }

    /**
     * Advances a queued run as far as one tick allows.
     *
     * @return the refreshed run when execution should continue, or {@code null} when this tick is done
     */
    PipelineRun advance(PipelineRun run, Instant now) {
        if (run.status() != PipelineRunStatus.QUEUED) {
            return run;
        }
        PipelineAdmissionStore store = admission.get();
        if (expireIfExpired(run, store, now)) {
            return null;
        }
        if (leases.queuedLeaseLapsed(run, now)) {
            return null;
        }
        PipelineStagePlanner.AdmissionClaim claim = unitOfWork.run(() -> claimAdmission(run, store, now));
        if (terminateByClaim(run, claim)) {
            return null;
        }
        recordAdmitted(run, store, now);
        return this.store.findRun(run.tenantId(), run.id()).orElseThrow();
    }

    private record QueueAdmission(boolean proceed, PipelineQueueItem item) {}

    private boolean expireIfExpired(PipelineRun run, PipelineAdmissionStore store, Instant now) {
        boolean expired = run.execution().definitionFormatVersion() == 2
                && run.execution().queueExpiresAt() != null
                && !now.isBefore(run.execution().queueExpiresAt());
        if (!expired) {
            return false;
        }
        if (store != null) {
            PipelineQueueItem item = store.findQueueItemForSubject(
                            run.tenantId(), PipelineQueueItem.SubjectType.RUN, run.id())
                    .orElse(null);
            if (item != null && store.expireQueueItem(run.tenantId(), item.id(), now)) {
                planner.auditQueue(run, item, "pipeline.queue.expire", "QUEUE_EXPIRED", now);
            }
        }
        finishRun(run, PipelineRunStatus.CANCELLED, "QUEUE_EXPIRED", "run admission queue expired");
        return true;
    }

    private PipelineStagePlanner.AdmissionClaim claimAdmission(
            PipelineRun run, PipelineAdmissionStore store, Instant now) {
        if (store != null) {
            store.lockAdmission(run.tenantId());
        }
        PipelineStagePlanner.Admission decision = planner.runAdmission(run);
        if (decision != PipelineStagePlanner.Admission.ADMIT) {
            return new PipelineStagePlanner.AdmissionClaim(decision, false);
        }
        QueueAdmission queue = admitQueue(run, store, now);
        if (!queue.proceed()) {
            return new PipelineStagePlanner.AdmissionClaim(PipelineStagePlanner.Admission.WAIT, false);
        }
        boolean claimed = leases.claimQueued(run, now);
        if (claimed && queue.item() != null) {
            planner.auditQueue(run, queue.item(), "pipeline.queue.admit", "ADMITTED", now);
        }
        return new PipelineStagePlanner.AdmissionClaim(
                claimed ? PipelineStagePlanner.Admission.ADMIT : PipelineStagePlanner.Admission.WAIT, claimed);
    }

    private QueueAdmission admitQueue(PipelineRun run, PipelineAdmissionStore store, Instant now) {
        if (store == null) {
            return new QueueAdmission(true, null);
        }
        PipelineQueueItem item = store.findQueueItemForSubject(
                        run.tenantId(), PipelineQueueItem.SubjectType.RUN, run.id())
                .orElse(null);
        if (item == null || item.state() == PipelineQueueItem.State.ADMITTED) {
            return new QueueAdmission(true, null);
        }
        String token = UUID.randomUUID().toString();
        if (!store.claimQueueItem(run.tenantId(), item.id(), token, now.plusSeconds(30), now)
                || !store.admitQueueItem(run.tenantId(), item.id(), token, now)) {
            return new QueueAdmission(false, null);
        }
        return new QueueAdmission(true, item);
    }

    private boolean terminateByClaim(PipelineRun run, PipelineStagePlanner.AdmissionClaim claim) {
        if (claim.decision() == PipelineStagePlanner.Admission.WAIT || !claim.claimed()) {
            return true;
        }
        if (claim.decision() == PipelineStagePlanner.Admission.SKIP) {
            finishRun(run, PipelineRunStatus.CANCELLED, "QUEUE_SKIPPED", "run skipped by concurrency policy");
            return true;
        }
        if (claim.decision() == PipelineStagePlanner.Admission.FAIL) {
            finishRun(run, PipelineRunStatus.FAILED, "PIPELINE_CONCURRENCY_LIMIT", "run admission limit reached");
            return true;
        }
        return false;
    }

    private void recordAdmitted(PipelineRun run, PipelineAdmissionStore store, Instant now) {
        metrics.queueWaited(Duration.between(run.createdAt(), now));
        if (store != null) {
            metrics.queueDepth(run.tenantId(), store.countWaitingQueueItems(run.tenantId()));
            finalizer.recordConcurrency(run);
        }
    }

    private void finishRun(PipelineRun run, PipelineRunStatus status, String code, String message) {
        finalizer.finish(run, status, code, message);
    }
}
