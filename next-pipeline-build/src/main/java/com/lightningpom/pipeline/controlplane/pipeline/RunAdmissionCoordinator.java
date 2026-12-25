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
        PipelineRun queuedRun = run;
        if (run.execution().definitionFormatVersion() == 2
                && run.execution().queueExpiresAt() != null
                && !now.isBefore(run.execution().queueExpiresAt())) {
            if (store != null) {
                PipelineQueueItem item = store.findQueueItemForSubject(
                                queuedRun.tenantId(), PipelineQueueItem.SubjectType.RUN, queuedRun.id())
                        .orElse(null);
                if (item != null && store.expireQueueItem(queuedRun.tenantId(), item.id(), now)) {
                    planner.auditQueue(queuedRun, item, "pipeline.queue.expire", "QUEUE_EXPIRED", now);
                }
            }
            finishRun(run, PipelineRunStatus.CANCELLED, "QUEUE_EXPIRED", "run admission queue expired");
            return null;
        }
        if (leases.queuedLeaseLapsed(run, now)) {
            return null;
        }
        PipelineStagePlanner.AdmissionClaim claim = unitOfWork.run(() -> {
            if (store != null) {
                store.lockAdmission(queuedRun.tenantId());
            }
            PipelineStagePlanner.Admission decision = planner.runAdmission(queuedRun);
            if (decision != PipelineStagePlanner.Admission.ADMIT) {
                return new PipelineStagePlanner.AdmissionClaim(decision, false);
            }
            PipelineQueueItem admittedItem = null;
            if (store != null) {
                PipelineQueueItem item = store.findQueueItemForSubject(
                                queuedRun.tenantId(), PipelineQueueItem.SubjectType.RUN, queuedRun.id())
                        .orElse(null);
                if (item != null && item.state() != PipelineQueueItem.State.ADMITTED) {
                    String token = UUID.randomUUID().toString();
                    if (!store.claimQueueItem(queuedRun.tenantId(), item.id(), token, now.plusSeconds(30), now)
                            || !store.admitQueueItem(queuedRun.tenantId(), item.id(), token, now)) {
                        return new PipelineStagePlanner.AdmissionClaim(PipelineStagePlanner.Admission.WAIT, false);
                    }
                    admittedItem = item;
                }
            }
            boolean claimed = leases.claimQueued(queuedRun, now);
            if (claimed && admittedItem != null) {
                planner.auditQueue(queuedRun, admittedItem, "pipeline.queue.admit", "ADMITTED", now);
            }
            return new PipelineStagePlanner.AdmissionClaim(
                    claimed ? PipelineStagePlanner.Admission.ADMIT : PipelineStagePlanner.Admission.WAIT, claimed);
        });
        if (claim.decision() == PipelineStagePlanner.Admission.WAIT || !claim.claimed()) {
            return null;
        }
        if (claim.decision() == PipelineStagePlanner.Admission.SKIP) {
            finishRun(run, PipelineRunStatus.CANCELLED, "QUEUE_SKIPPED", "run skipped by concurrency policy");
            return null;
        }
        if (claim.decision() == PipelineStagePlanner.Admission.FAIL) {
            finishRun(run, PipelineRunStatus.FAILED, "PIPELINE_CONCURRENCY_LIMIT", "run admission limit reached");
            return null;
        }
        metrics.queueWaited(Duration.between(run.createdAt(), now));
        if (store != null) {
            metrics.queueDepth(run.tenantId(), store.countWaitingQueueItems(run.tenantId()));
            finalizer.recordConcurrency(run);
        }
        return this.store.findRun(run.tenantId(), run.id()).orElseThrow();
    }

    private void finishRun(PipelineRun run, PipelineRunStatus status, String code, String message) {
        finalizer.finish(run, status, code, message);
    }
}
