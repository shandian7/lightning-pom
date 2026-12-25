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
import com.lightningpom.core.alert.AlertChannel;
import com.lightningpom.core.alert.AlertChannelCipher;
import com.lightningpom.core.alert.AlertChannelConfig;
import com.lightningpom.core.alert.AlertChannelSender;
import com.lightningpom.core.alert.AlertChannelStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineNotificationDelivery;
import com.lightningpom.pipeline.core.pipeline.PipelineNotificationStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineState;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.protocol.BuildLogStream;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import tools.jackson.databind.ObjectMapper;

/**
 * The notification face of a pipeline run: one delivery row is claimed, attempted, and either marked sent or
 * dead, and the stage follows it.
 *
 * <p>It exists apart from the executor because a notification is a conversation with a channel that can be slow
 * or broken, while the executor's job is the state machine. The claim and the retry ladder are the point: every
 * instance sees the same due rows, and only the claim winner sends.
 */
final class PipelineNotificationDispatcher {

    /** What the dispatcher needs back from the state machine it reports to. */
    interface Host {
        PipelineStageSnapshot definition(PipelineRun run, PipelineStageRun stage);

        boolean finishStage(
                PipelineRun run,
                PipelineStageSnapshot definition,
                PipelineStageRun stage,
                PipelineStageStatus status,
                String code,
                String message,
                String reason);

        void driveRun(PipelineRun run);
    }

    private static final int NOTIFY_ATTEMPTS = 3;
    private static final Duration RETRY_DELAY = Duration.ofSeconds(30);

    private final PipelineStore store;
    private final AlertChannelStore channels;
    private final AlertChannelCipher channelCipher;
    private final AlertChannelSender channelSender;
    private final UnitOfWork unitOfWork;
    private final Clock clock;
    private final PipelineLogSink logs;
    private final PipelineCancellationDispatcher cancellations;
    private final ObjectMapper mapper;
    private final Host host;

    PipelineNotificationDispatcher(
            PipelineStore store,
            AlertChannelStore channels,
            AlertChannelCipher channelCipher,
            AlertChannelSender channelSender,
            UnitOfWork unitOfWork,
            Clock clock,
            PipelineLogSink logs,
            PipelineCancellationDispatcher cancellations,
            ObjectMapper mapper,
            Host host) {
        this.store = store;
        this.channels = channels;
        this.channelCipher = channelCipher;
        this.channelSender = channelSender;
        this.unitOfWork = unitOfWork;
        this.clock = clock;
        this.logs = logs;
        this.cancellations = cancellations;
        this.mapper = mapper;
        this.host = host;
    }

    /** Follows a stage whose delivery row has already reached a terminal status. */
    void observe(PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage) {
        PipelineNotificationDelivery delivery = store.notification(run.tenantId(), stage.notificationDeliveryId())
                .orElse(null);
        if (delivery == null) {
            return;
        }
        if (delivery.status() == PipelineNotificationStatus.SENT) {
            host.finishStage(run, definition, stage, PipelineStageStatus.SUCCEEDED, null, null, null);
        } else if (delivery.status() == PipelineNotificationStatus.DEAD) {
            host.finishStage(run, definition, stage, PipelineStageStatus.SUCCEEDED, null, null, "NOTIFY_DELIVERY_DEAD");
        } else if (delivery.status() == PipelineNotificationStatus.CANCELLED) {
            host.finishStage(
                    run, definition, stage, PipelineStageStatus.CANCELLED, null, null, "CANCELLED_BEFORE_START");
        }
    }

    /** Sends every due delivery this instance can claim; a lost claim belongs to another instance. */
    void retryDue(Instant now) {
        for (PipelineNotificationDelivery delivery : store.dueNotifications(now, 100)) {
            PipelineStageRun stage =
                    store.findStage(delivery.tenantId(), delivery.stageRunId()).orElse(null);
            PipelineRun run = stage == null
                    ? null
                    : store.findRun(delivery.tenantId(), stage.runId()).orElse(null);
            if (run == null || stage == null) {
                continue;
            }
            if (run.cancelRequestedAt() != null) {
                cancellations.dispatch(run);
                continue;
            }
            Instant claimUntil = now.plus(RETRY_DELAY);
            if (!store.claimNotification(
                    delivery.tenantId(), delivery.id(), delivery.nextAttemptAt(), claimUntil, run.fencingToken())) {
                continue;
            }
            PipelineStageSnapshot definition = host.definition(run, stage);
            if (definition != null) {
                attemptClaimed(run, stage, claimUntil, delivery.attempts());
            }
        }
    }

    void attemptClaimed(PipelineRun run, PipelineStageRun stage, Instant claimUntil, int expectedAttempts) {
        PipelineStageSnapshot definition = host.definition(run, stage);
        if (definition == null) {
            return;
        }
        PipelineNotificationDelivery delivery = store.notification(run.tenantId(), stage.notificationDeliveryId())
                .orElse(null);
        if (delivery == null || !isCurrentAttempt(delivery, claimUntil, expectedAttempts)) {
            return;
        }
        AlertChannel channel = channels.find(
                        TenantId.parse(run.tenantId().toString()),
                        definition.config().channelId())
                .orElse(null);
        if (channel == null || !channel.enabled()) {
            failDelivery(run, stage, definition, delivery, "NOTIFY_SUBMIT_FAILED", claimUntil, expectedAttempts);
            return;
        }
        AlertChannelConfig channelConfig;
        String body;
        try {
            channelConfig = channelCipher.open(channel.config());
            body = notificationBody(run, definition);
        } catch (RuntimeException e) {
            failDelivery(run, stage, definition, delivery, bounded(e.getMessage()), claimUntil, expectedAttempts);
            return;
        }
        int attempts = delivery.attempts() + 1;
        Instant startedAt = clock.instant();
        if (!store.markNotificationSendStarted(
                run.tenantId(), delivery.id(), claimUntil, expectedAttempts, startedAt, run.fencingToken())) {
            return;
        }
        try {
            AlertChannelSender.Delivery result = channelSender.send(
                    channel, channelConfig, "[LightningPom] Pipeline " + run.runNo(), body, startedAt);
            completeSend(run, stage, delivery, result, attempts, startedAt, claimUntil, expectedAttempts);
        } catch (RuntimeException e) {
            recordSendFailure(run, stage, delivery, attempts, startedAt, claimUntil, expectedAttempts, e);
        }
    }

    private static boolean isCurrentAttempt(
            PipelineNotificationDelivery delivery, Instant claimUntil, int expectedAttempts) {
        return delivery.status() == PipelineNotificationStatus.PENDING
                && delivery.sendStartedAt() == null
                && delivery.nextAttemptAt() != null
                && delivery.nextAttemptAt().equals(claimUntil)
                && delivery.attempts() == expectedAttempts;
    }

    private void failDelivery(
            PipelineRun run,
            PipelineStageRun stage,
            PipelineStageSnapshot definition,
            PipelineNotificationDelivery delivery,
            String reason,
            Instant claimUntil,
            int expectedAttempts) {
        dead(run, stage, delivery, reason, claimUntil, expectedAttempts);
        host.finishStage(run, definition, stage, PipelineStageStatus.FAILED, "NOTIFY_SUBMIT_FAILED", null, null);
    }

    private void completeSend(
            PipelineRun run,
            PipelineStageRun stage,
            PipelineNotificationDelivery delivery,
            AlertChannelSender.Delivery result,
            int attempts,
            Instant startedAt,
            Instant claimUntil,
            int expectedAttempts) {
        PipelineNotificationStatus status =
                result.sent() ? PipelineNotificationStatus.SENT : PipelineNotificationStatus.DEAD;
        PipelineNotificationDelivery updated = new PipelineNotificationDelivery(
                delivery.id(),
                delivery.tenantId(),
                delivery.stageRunId(),
                delivery.channelId(),
                startedAt,
                status,
                attempts,
                null,
                clock.instant(),
                result.detail(),
                delivery.createdAt(),
                clock.instant());
        boolean written = unitOfWork.run(() -> store.updateNotification(
                        updated, run.fencingToken(), claimUntil, expectedAttempts)
                || store.updateNotificationAfterCancel(updated, run.fencingToken(), claimUntil, expectedAttempts));
        if (!written) {
            return;
        }
        PipelineRun current = store.findRun(run.tenantId(), run.id()).orElse(null);
        if (current != null && !current.isTerminal()) {
            logs.write(
                    run,
                    stage,
                    BuildLogStream.STDOUT,
                    "notification=" + status + " attempt=" + attempts + " detail=" + result.detail() + "\n");
        }
        host.driveRun(run);
    }

    private void recordSendFailure(
            PipelineRun run,
            PipelineStageRun stage,
            PipelineNotificationDelivery delivery,
            int attempts,
            Instant startedAt,
            Instant claimUntil,
            int expectedAttempts,
            RuntimeException failure) {
        PipelineRun current = store.findRun(run.tenantId(), run.id()).orElse(null);
        boolean cancelRequested = current != null && current.cancelRequestedAt() != null;
        boolean retry = !cancelRequested && attempts < NOTIFY_ATTEMPTS;
        PipelineNotificationDelivery updated = new PipelineNotificationDelivery(
                delivery.id(),
                delivery.tenantId(),
                delivery.stageRunId(),
                delivery.channelId(),
                retry ? null : startedAt,
                retry ? PipelineNotificationStatus.PENDING : PipelineNotificationStatus.DEAD,
                attempts,
                retry ? clock.instant().plus(RETRY_DELAY) : null,
                clock.instant(),
                bounded(failure.getMessage()),
                delivery.createdAt(),
                clock.instant());
        boolean written = unitOfWork.run(() -> cancelRequested
                ? store.updateNotificationAfterCancel(updated, run.fencingToken(), claimUntil, expectedAttempts)
                : store.updateNotification(updated, run.fencingToken(), claimUntil, expectedAttempts));
        if (written && !retry) {
            host.driveRun(run);
        }
    }

    private void dead(
            PipelineRun run,
            PipelineStageRun stage,
            PipelineNotificationDelivery delivery,
            String reason,
            Instant claimUntil,
            int expectedAttempts) {
        PipelineNotificationDelivery updated = new PipelineNotificationDelivery(
                delivery.id(),
                delivery.tenantId(),
                delivery.stageRunId(),
                delivery.channelId(),
                delivery.sendStartedAt(),
                PipelineNotificationStatus.DEAD,
                delivery.attempts() + 1,
                null,
                clock.instant(),
                reason,
                delivery.createdAt(),
                clock.instant());
        unitOfWork.run(() -> store.updateNotification(updated, run.fencingToken(), claimUntil, expectedAttempts));
    }

    private String notificationBody(PipelineRun run, PipelineStageSnapshot definition) {
        String failed = store.stages(run.tenantId(), run.id()).stream()
                .filter(stage -> stage.status() == PipelineStageStatus.FAILED)
                .map(PipelineStageRun::stageKey)
                .findFirst()
                .orElse("");
        String body = "pipeline=" + definitionSnapshotName(run) + "\nrunNo=" + run.runNo()
                + "\nstatus=" + PipelineState.summarize(store.stages(run.tenantId(), run.id()), false)
                + "\nfailedStage=" + failed + "\n";
        return body.length() > 4096 ? body.substring(0, 4096) : body;
    }

    private String definitionSnapshotName(PipelineRun run) {
        try {
            return mapper.readValue(run.definitionSnapshotJson(), PipelineDefinitionSnapshot.class)
                    .name();
        } catch (RuntimeException _) {
            return run.id().toString();
        }
    }

    private static String bounded(String message) {
        if (message == null) {
            return "";
        }
        return message.length() > 512 ? message.substring(0, 512) : message;
    }
}
