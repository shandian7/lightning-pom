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

import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.pipeline.core.pipeline.PipelineAdmissionStore;
import com.lightningpom.pipeline.core.pipeline.PipelineQueueItem;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRowRole;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.protocol.BuildLogStream;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.function.Supplier;

/**
 * Writing a stage's terminal state: the outputs, the aggregate it rolls into, the queue item and lock it held,
 * the metrics that come after, and the log line.
 *
 * <p>Moved out of {@link PipelineExecutor} so finishing a stage is one named step rather than an eighty-line
 * block inside the driver. The {@link UnitOfWork} boundary, the retry decision order and every store call are
 * verbatim; the executor supplies only the continuation that re-drives the run once the write landed.
 */
final class PipelineStageFinisher {

    private final PipelineStore store;
    private final UnitOfWork unitOfWork;
    private final Supplier<PipelineAdmissionStore> admission;
    private final PipelineStagePlanner planner;
    private final PipelineMetrics metrics;
    private final PipelineLogSink logs;
    private final Clock clock;
    private final PipelineGraphScheduler graphScheduler;
    private final Resume resume;

    PipelineStageFinisher(
            PipelineStore store,
            UnitOfWork unitOfWork,
            Supplier<PipelineAdmissionStore> admission,
            PipelineStagePlanner planner,
            PipelineMetrics metrics,
            PipelineLogSink logs,
            Clock clock,
            PipelineGraphScheduler graphScheduler,
            Resume resume) {
        this.store = store;
        this.unitOfWork = unitOfWork;
        this.admission = admission;
        this.planner = planner;
        this.metrics = metrics;
        this.logs = logs;
        this.clock = clock;
        this.graphScheduler = graphScheduler;
        this.resume = resume;
    }

    /** Re-drives the run after a successful finish; the executor owns when that happens. */
    interface Resume {
        void drive(PipelineRun run);
    }

    boolean finishStage(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageRun stage,
            PipelineStageStatus status,
            String code,
            String message,
            String reason) {
        if (stage.isTerminal()) {
            return true;
        }
        Instant now = clock.instant();
        boolean graphAttempt =
                run.execution().definitionFormatVersion() == 2 && stage.rowRole() == PipelineStageRowRole.ATTEMPT;
        String outputsJson = graphAttempt && status == PipelineStageStatus.SUCCEEDED
                ? graphScheduler.evaluateGraphOutputs(run, definition, stage)
                : stage.execution().outputsJson();
        if (graphAttempt && status == PipelineStageStatus.SUCCEEDED && outputsJson == null) {
            status = PipelineStageStatus.FAILED;
            code = "OUTPUT_INVALID";
            message = "stage output validation failed";
        }
        boolean retry = graphAttempt && graphScheduler.shouldRetryGraph(run, definition, stage, status, code);
        Instant nextRetryAt = retry ? now.plus(graphScheduler.retryDelay(definition, stage.currentAttempt())) : null;
        PipelineStageStatus finalStatus = status;
        String finalCode = code;
        String finalMessage = message;
        boolean written = unitOfWork.run(() -> {
            boolean finished = store.finishStage(
                    run.tenantId(),
                    run.id(),
                    stage.id(),
                    run.fencingToken(),
                    finalStatus,
                    finalCode,
                    finalMessage,
                    reason,
                    now);
            if (!finished) {
                return false;
            }
            PipelineAdmissionStore admissionStore = admission.get();
            if (admissionStore != null) {
                PipelineQueueItem item = admissionStore
                        .findQueueItemForSubject(stage.tenantId(), PipelineQueueItem.SubjectType.STAGE, stage.id())
                        .orElse(null);
                if (item != null && admissionStore.cancelQueueItem(stage.tenantId(), item.id(), now)) {
                    planner.auditQueue(run, item, "pipeline.queue.cancel", reason, now);
                }
                String lockKey = stage.execution().concurrencyKey() == null
                                || stage.execution().concurrencyKey().isBlank()
                        ? "stage:" + stage.stageKey()
                        : stage.execution().concurrencyKey();
                boolean released = admissionStore.releaseResourceLock(stage.tenantId(), lockKey, stage.id(), now);
            }
            if (graphAttempt) {
                store.setStageOutputs(run.tenantId(), stage.id(), outputsJson, now);
                if (stage.aggregateStageRunId() != null) {
                    store.updateStageAggregate(
                            run.tenantId(),
                            stage.aggregateStageRunId(),
                            retry ? PipelineStageStatus.QUEUED : finalStatus,
                            retry ? null : finalCode,
                            retry ? null : finalMessage,
                            retry ? null : reason,
                            stage.currentAttempt(),
                            nextRetryAt,
                            retry ? finalCode : stage.execution().lastFailureCode(),
                            outputsJson,
                            retry ? null : now,
                            now);
                }
            }
            return true;
        });
        if (written) {
            if (definition.kind() == PipelineStageKind.APPROVAL && stage.startedAt() != null) {
                metrics.approvalWaited(Duration.between(stage.startedAt(), now));
            }
            if (retry) {
                metrics.retry(definition.kind(), "SCHEDULED");
            }
            PipelineAdmissionStore admissionStore = admission.get();
            if (admissionStore != null) {
                metrics.queueDepth(run.tenantId(), admissionStore.countWaitingQueueItems(run.tenantId()));
                metrics.concurrencyInUse("GLOBAL", store.countAllActiveStages());
            }
            logs.write(
                    run,
                    stage,
                    BuildLogStream.STDOUT,
                    "stage=" + status + " reason=" + reason + " errorCode=" + code + "\n");
            if (stage.startedAt() != null) {
                metrics.stageFinished(definition.kind(), status, Duration.between(stage.startedAt(), now));
            }
            resume.drive(run);
        }
        return written;
    }
}
