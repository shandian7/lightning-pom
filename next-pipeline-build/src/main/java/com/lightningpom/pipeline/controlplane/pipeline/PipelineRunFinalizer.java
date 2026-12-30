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
import com.lightningpom.pipeline.core.pipeline.PipelineStageRowRole;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineState;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Brings a run to its terminal row and releases everything the run held: outputs, the admission queue entry,
 * resource locks and the chain outbox.
 *
 * <p>Moved out of {@link PipelineExecutor} so the driver's finish calls read as one decision instead of a
 * twenty-line transaction. The {@link UnitOfWork} boundary, the order of writes and the metrics recorded after
 * it are exactly what the executor did. Both collaborators are read through a supplier at finish time: each can
 * still be unconfigured when this object is constructed, and method injection happens after that constructor.
 */
final class PipelineRunFinalizer {

    private static final Logger LOG = LoggerFactory.getLogger(PipelineRunFinalizer.class);

    private final PipelineStore store;
    private final UnitOfWork unitOfWork;
    private final Supplier<PipelineAdmissionStore> admission;
    private final PipelineStagePlanner planner;
    private final Supplier<PipelineChainOutbox> chainOutbox;
    private final PipelineMetrics metrics;
    private final Clock clock;
    private final PipelineGraphScheduler graphScheduler;

    PipelineRunFinalizer(
            PipelineStore store,
            UnitOfWork unitOfWork,
            Supplier<PipelineAdmissionStore> admission,
            PipelineStagePlanner planner,
            Supplier<PipelineChainOutbox> chainOutbox,
            PipelineMetrics metrics,
            Clock clock,
            PipelineGraphScheduler graphScheduler) {
        this.store = store;
        this.unitOfWork = unitOfWork;
        this.admission = admission;
        this.planner = planner;
        this.chainOutbox = chainOutbox;
        this.metrics = metrics;
        this.clock = clock;
        this.graphScheduler = graphScheduler;
    }

    /** Writes the terminal row and releases the run's holds; a spent transition is a no-op. */
    void finish(PipelineRun run, PipelineRunStatus status, String code, String message) {
        if (!PipelineState.canRunTransition(run.status(), status)) {
            LOG.trace("pipeline run {} already left {}, skipping finish as {}", run.id(), run.status(), status);
            return;
        }
        Instant now = clock.instant();
        boolean finished = unitOfWork.run(() -> {
            if (run.execution().definitionFormatVersion() == 2) {
                store.setRunOutputs(run.tenantId(), run.id(), aggregateRunOutputs(run), now);
            }
            boolean updated = store.finishRun(run.tenantId(), run.id(), run.fencingToken(), status, code, message, now);
            releaseAdmissionHolds(run, code, updated, now);
            enqueueChainOutbox(run, updated, now);
            return updated;
        });
        if (finished) {
            recordFinishedMetrics(run, status);
        }
    }

    private void releaseAdmissionHolds(PipelineRun run, String code, boolean updated, Instant now) {
        PipelineAdmissionStore admissionStore = admission.get();
        if (!updated || admissionStore == null) {
            return;
        }
        PipelineQueueItem item = admissionStore
                .findQueueItemForSubject(run.tenantId(), PipelineQueueItem.SubjectType.RUN, run.id())
                .orElse(null);
        if (item != null && admissionStore.cancelQueueItem(run.tenantId(), item.id(), now)) {
            planner.auditQueue(run, item, "pipeline.queue.cancel", code, now);
        }
        admissionStore.releaseResourceLocksForRun(run.tenantId(), run.id(), now);
    }

    private void enqueueChainOutbox(PipelineRun run, boolean updated, Instant now) {
        PipelineChainOutbox outbox = chainOutbox.get();
        if (updated && outbox != null) {
            outbox.enqueue(run.tenantId(), run.id(), now);
        }
    }

    private void recordFinishedMetrics(PipelineRun run, PipelineRunStatus status) {
        metrics.runFinished(status, run.triggerSource());
        PipelineAdmissionStore admissionStore = admission.get();
        if (admissionStore != null) {
            metrics.queueDepth(run.tenantId(), admissionStore.countWaitingQueueItems(run.tenantId()));
            recordConcurrency(run);
        }
    }

    void recordConcurrency(PipelineRun run) {
        metrics.concurrencyInUse("GLOBAL", store.countAllActiveRuns());
        metrics.concurrencyInUse("TENANT:" + run.tenantId(), store.countActiveRuns(run.tenantId()));
        metrics.concurrencyInUse(
                "DEFINITION:" + run.definitionId(),
                store.countActiveRunsByDefinition(run.tenantId(), run.definitionId()));
    }

    private String aggregateRunOutputs(PipelineRun run) {
        Map<String, Object> outputs = new LinkedHashMap<>();
        for (PipelineStageRun stage : store.stages(run.tenantId(), run.id())) {
            if (stage.rowRole() != PipelineStageRowRole.AGGREGATE
                    || stage.execution().parentStageRunId() != null) {
                continue;
            }
            for (Map.Entry<String, Object> output : graphScheduler
                    .graphOutputs(List.of(stage))
                    .get(stage.stageKey())
                    .entrySet()) {
                if (outputs.putIfAbsent(output.getKey(), output.getValue()) != null) {
                    LOG.warn("pipeline run {} has duplicate output name {}", run.id(), output.getKey());
                }
            }
        }
        return PipelinePayloads.writeRunOutputs(outputs);
    }
}
