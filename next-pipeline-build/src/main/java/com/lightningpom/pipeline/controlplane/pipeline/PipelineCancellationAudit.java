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

import com.lightningpom.controlplane.session.PipelineProgressEvent;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.pipeline.core.pipeline.PipelineCancelResult;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.pipeline.core.usecase.RunPipelineUseCase;
import com.lightningpom.protocol.StageExitAck;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/** 取消 ACK 与审计在同一事务落库，恢复重连也不会静默丢失确认结果。 */
@Component
@ConditionalOnProperty(name = "lightningpom.pipeline.enabled", havingValue = "true", matchIfMissing = true)
public class PipelineCancellationAudit {

    private static final Logger LOG = LoggerFactory.getLogger(PipelineCancellationAudit.class);

    private final PipelineStore store;
    private final BuildRunStore builds;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final Clock clock;
    private final PipelineMetrics metrics;
    private final ApplicationEventPublisher events;

    public PipelineCancellationAudit(
            PipelineStore store,
            BuildRunStore builds,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            Clock clock,
            PipelineMetrics metrics,
            ApplicationEventPublisher events) {
        this.store = store;
        this.builds = builds;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.clock = clock;
        this.metrics = metrics;
        this.events = events;
    }

    public void acknowledge(AgentRecord agent, StageExitAck ack) {
        final UUID runId;
        final UUID stageRunId;
        final PipelineCancelResult result;
        String rawRunId = ack.runId();
        String rawStageRunId = ack.stageRunId();
        var rawResult = ack.result();
        if (rawRunId == null || rawStageRunId == null || rawResult == null) {
            LOG.warn("ignoring incomplete pipeline stage exit acknowledgement from agent {}", agent.id());
            return;
        }
        try {
            runId = UUID.fromString(rawRunId);
            stageRunId = UUID.fromString(rawStageRunId);
            result = PipelineCancelResult.valueOf(rawResult.name());
        } catch (IllegalArgumentException invalid) {
            LOG.warn("ignoring malformed pipeline stage exit acknowledgement from agent {}", agent.id(), invalid);
            return;
        }
        UUID tenantId = agent.tenant().value();
        PipelineStageRun stage = store.findStage(tenantId, stageRunId)
                .filter(found -> found.runId().equals(runId))
                .orElse(null);
        PipelineCancelResult confirmed = ack.descendantsExited() ? result : PipelineCancelResult.TIMEOUT;
        PipelineRun run = store.findRun(tenantId, runId).orElse(null);
        unitOfWork.run(() -> {
            boolean written = store.acknowledgeStageCancel(
                    tenantId,
                    runId,
                    stageRunId,
                    ack.attempt(),
                    ack.ackToken(),
                    confirmed,
                    ack.descendantsExited(),
                    false,
                    clock.instant());
            boolean late = false;
            if (!written) {
                // The run was written off before the machine answered (recovery, or a cancellation deadline
                // that passed). The verdict stands; the answer is still worth keeping, because "the process is
                // gone" is the one fact that lets the console stop saying it could not confirm.
                late = store.recordLateCancelAck(
                        tenantId, runId, stageRunId, ack.attempt(), ack.ackToken(), confirmed, clock.instant());
                written = late;
            }
            boolean buildWritten = false;
            if (stage != null && stage.buildRunId() != null) {
                // StageExitAck.runId is the pipeline run id. The build row must be resolved through the stage,
                // not by treating that pipeline id as a build run id.
                buildWritten = builds.acknowledgeCancel(
                        TenantId.parse(tenantId.toString()),
                        stage.buildRunId(),
                        ack.ackToken(),
                        ack.result(),
                        ack.descendantsExited(),
                        clock.instant());
            }
            if (written || buildWritten) {
                if (written && stage != null && stage.cancelRequestedAt() != null) {
                    metrics.cancelAckConverged(Duration.between(stage.cancelRequestedAt(), clock.instant()));
                }
                audit.append(AuditEvent.of(
                        TenantId.parse(tenantId.toString()),
                        "agent:" + agent.id(),
                        RunPipelineUseCase.CANCEL,
                        AuditTargets.PIPELINE_RUN + runId,
                        AuditDetails.of(
                                "runId", runId.toString(),
                                "runNo", run == null ? null : run.runNo(),
                                "stageRunId", stageRunId.toString(),
                                "attempt", ack.attempt(),
                                "outcome", confirmed.name(),
                                "late", late),
                        clock.instant()));
            }
            return null;
        });
        CompletableFuture.runAsync(() -> events.publishEvent(new PipelineProgressEvent("CANCEL_ACK:" + stageRunId)));
    }
}
