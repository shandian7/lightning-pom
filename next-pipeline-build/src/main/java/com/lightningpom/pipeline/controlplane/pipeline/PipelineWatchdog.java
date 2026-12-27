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
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineNotificationDelivery;
import com.lightningpom.pipeline.core.pipeline.PipelineNotificationStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineNotificationStore;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunStore;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStore;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.ObjectMapper;

/** The stage watchdog half of {@link PipelineReconciler}: deadlines, notification timeouts and cancel acks. */
final class PipelineWatchdog {

    private static final Logger LOG = LoggerFactory.getLogger(PipelineWatchdog.class);

    private final PipelineRunStore runs;
    private final PipelineStageStore stages;
    private final PipelineNotificationStore notifications;
    private final Clock clock;
    private final Duration lease;
    private final PipelineCancellationDispatcher cancellations;
    private final ObjectMapper mapper;

    PipelineWatchdog(
            PipelineRunStore runs,
            PipelineStageStore stages,
            PipelineNotificationStore notifications,
            Clock clock,
            Duration lease,
            PipelineCancellationDispatcher cancellations,
            ObjectMapper mapper) {
        this.runs = runs;
        this.stages = stages;
        this.notifications = notifications;
        this.clock = clock;
        this.lease = lease;
        this.cancellations = cancellations;
        this.mapper = mapper;
    }

    void watchdog(PipelineRun run, PipelineStageRun stage, Instant now) {
        PipelineStageSnapshot definition = definition(run, stage);
        if (definition == null) {
            return;
        }
        if (run.execution().definitionFormatVersion() == 2) {
            watchdogGraph(run, definition, stage, now);
            return;
        }
        if (definition.kind() == PipelineStageKind.NOTIFY) {
            watchdogNotification(run, stage, now);
            return;
        }
        watchdogDeadline(run, definition, stage, now);
    }

    /** The v2 graph watchdog: notify delivery timeout, cancel-acknowledgement timeout, or stage deadline. */
    private void watchdogGraph(PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage, Instant now) {
        if (definition.kind() == PipelineStageKind.NOTIFY) {
            PipelineNotificationDelivery delivery = notifications
                    .notification(run.tenantId(), stage.notificationDeliveryId())
                    .orElse(null);
            if (delivery == null) {
                stages.finishStage(
                        run.tenantId(),
                        run.id(),
                        stage.id(),
                        run.fencingToken(),
                        PipelineStageStatus.FAILED,
                        "NOTIFY_SUBMIT_FAILED",
                        null,
                        null,
                        now);
                return;
            }
            PipelineNotificationDelivery dead = deadNotification(delivery, now);
            notifications.updateNotification(dead, run.fencingToken());
            stages.finishStage(
                    run.tenantId(),
                    run.id(),
                    stage.id(),
                    run.fencingToken(),
                    PipelineStageStatus.SUCCEEDED,
                    null,
                    null,
                    "NOTIFY_DELIVERY_TIMEOUT",
                    now);
            return;
        }
        if (stage.cancelRequestedAt() != null
                && stage.timeoutDeadlineAt() != null
                && !now.isBefore(stage.timeoutDeadlineAt().plus(lease))) {
            stages.finishStage(
                    run.tenantId(),
                    run.id(),
                    stage.id(),
                    run.fencingToken(),
                    PipelineStageStatus.ABNORMAL,
                    "CANCEL_TIMEOUT",
                    "no clean exit acknowledgement arrived",
                    null,
                    now);
            return;
        }
        stages.requestStageTimeout(run.tenantId(), stage.id(), UUID.randomUUID().toString(), now);
        PipelineStageRun requested =
                stages.findStage(run.tenantId(), stage.id()).orElse(stage);
        cancellations.dispatchStage(run, requested);
    }

    /** The v1 notify watchdog: a missing delivery fails the stage, a dead/pending delivery closes it. */
    private void watchdogNotification(PipelineRun run, PipelineStageRun stage, Instant now) {
        PipelineNotificationDelivery delivery = notifications
                .notification(run.tenantId(), stage.notificationDeliveryId())
                .orElse(null);
        if (delivery == null) {
            stages.finishStage(
                    run.tenantId(),
                    run.id(),
                    stage.id(),
                    run.fencingToken(),
                    PipelineStageStatus.FAILED,
                    "NOTIFY_SUBMIT_FAILED",
                    null,
                    null,
                    now);
            return;
        }
        if (delivery.status() == PipelineNotificationStatus.PENDING) {
            PipelineNotificationDelivery dead = deadNotification(delivery, now);
            notifications.updateNotification(dead, run.fencingToken());
            stages.finishStage(
                    run.tenantId(),
                    run.id(),
                    stage.id(),
                    run.fencingToken(),
                    PipelineStageStatus.SUCCEEDED,
                    null,
                    null,
                    "NOTIFY_DELIVERY_TIMEOUT",
                    now);
        } else {
            stages.finishStage(
                    run.tenantId(),
                    run.id(),
                    stage.id(),
                    run.fencingToken(),
                    PipelineStageStatus.SUCCEEDED,
                    null,
                    null,
                    delivery.status() == PipelineNotificationStatus.DEAD ? "NOTIFY_DELIVERY_DEAD" : null,
                    now);
        }
    }

    /** The v1 deadline watchdog: ask for cancel where a process can still be stopped, then fail the stage. */
    private void watchdogDeadline(
            PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage, Instant now) {
        if (definition.kind() == PipelineStageKind.BUILD
                || definition.kind() == PipelineStageKind.RELEASE
                || definition.kind() == PipelineStageKind.SCRIPT) {
            stages.requestStageCancel(
                    run.tenantId(), stage.id(), UUID.randomUUID().toString(), now);
            runs.requestRunCancel(run.tenantId(), run.id(), now.plusSeconds(1), now);
        }
        PipelineStageStatus status = definition.kind() == PipelineStageKind.SCRIPT
                ? PipelineStageStatus.FAILED
                : PipelineStageStatus.ABNORMAL;
        stages.finishStage(
                run.tenantId(),
                run.id(),
                stage.id(),
                run.fencingToken(),
                status,
                "TIMEOUT",
                "stage deadline elapsed",
                null,
                now);
        cancellations.dispatch(runs.findRun(run.tenantId(), run.id()).orElse(run));
    }

    void recoverStages(PipelineRun run, Instant now) {
        for (PipelineStageRun stage : stages.stages(run.tenantId(), run.id())) {
            if (stage.status() == PipelineStageStatus.RUNNING) {
                if (stage.rowRole() == com.lightningpom.pipeline.core.pipeline.PipelineStageRowRole.ATTEMPT) {
                    stages.requestStageCancel(
                            run.tenantId(), stage.id(), UUID.randomUUID().toString(), now);
                }
            } else if (stage.status() == PipelineStageStatus.QUEUED
                    || stage.status() == PipelineStageStatus.WAITING_APPROVAL) {
                // No process to stop: close the row now so the ack wait only covers real work.
                stages.finishStage(
                        run.tenantId(),
                        run.id(),
                        stage.id(),
                        run.fencingToken() + 1,
                        PipelineStageStatus.CANCELLED,
                        null,
                        null,
                        "RECOVERY",
                        now);
            }
        }
    }

    static CancelVerdict verdict(List<PipelineStageRun> stages, boolean failedBeforeCancel) {
        PipelineRunStatus status = failedBeforeCancel
                ? PipelineRunStatus.FAILED
                : com.lightningpom.pipeline.core.pipeline.PipelineState.summarize(stages, true);
        String errorCode = switch (status) {
            case FAILED ->
                stages.stream()
                        .filter(stage -> stage.status() == PipelineStageStatus.FAILED)
                        .map(PipelineStageRun::errorCode)
                        .filter(java.util.Objects::nonNull)
                        .findFirst()
                        .orElse("CANCEL_ACK_FAILED");
            case ABNORMAL -> "CANCEL_ACK_FAILED";
            default -> null;
        };
        String errorMessage = status == PipelineRunStatus.ABNORMAL ? "a stage did not confirm a clean stop" : null;
        return new CancelVerdict(status, errorCode, errorMessage);
    }

    static CancelVerdict verdictTimeout(List<PipelineStageRun> stages, boolean failedBeforeCancel) {
        PipelineRunStatus status = failedBeforeCancel
                ? PipelineRunStatus.FAILED
                : com.lightningpom.pipeline.core.pipeline.PipelineState.summarize(stages, true);
        String errorCode = status == PipelineRunStatus.FAILED
                ? stages.stream()
                        .filter(stage -> stage.status() == PipelineStageStatus.FAILED)
                        .map(PipelineStageRun::errorCode)
                        .filter(java.util.Objects::nonNull)
                        .findFirst()
                        .orElse("CANCEL_TIMEOUT")
                : status == PipelineRunStatus.ABNORMAL ? "CANCEL_TIMEOUT" : null;
        String errorMessage =
                status == PipelineRunStatus.ABNORMAL ? "cancellation was not acknowledged before its deadline" : null;
        return new CancelVerdict(status, errorCode, errorMessage);
    }

    record CancelVerdict(PipelineRunStatus status, String errorCode, String errorMessage) {}

    private PipelineNotificationDelivery deadNotification(PipelineNotificationDelivery delivery, Instant now) {
        return new PipelineNotificationDelivery(
                delivery.id(),
                delivery.tenantId(),
                delivery.stageRunId(),
                delivery.channelId(),
                delivery.sendStartedAt(),
                PipelineNotificationStatus.DEAD,
                delivery.attempts(),
                null,
                clock.instant(),
                "NOTIFY_DELIVERY_TIMEOUT",
                delivery.createdAt(),
                now);
    }

    private PipelineStageSnapshot definition(PipelineRun run, PipelineStageRun stage) {
        try {
            PipelineDefinitionSnapshot snapshot =
                    mapper.readValue(run.definitionSnapshotJson(), PipelineDefinitionSnapshot.class);
            return snapshot.stages().stream()
                    .filter(definition -> definition.stageKey().equals(stage.stageKey()))
                    .findFirst()
                    .orElse(null);
        } catch (RuntimeException e) {
            LOG.warn("cannot read snapshot for stage {} to apply watchdog", stage.id(), e);
            return null;
        }
    }
}
