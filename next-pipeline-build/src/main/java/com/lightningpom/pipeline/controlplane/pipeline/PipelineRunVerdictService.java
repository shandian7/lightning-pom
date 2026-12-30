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
import com.lightningpom.pipeline.core.pipeline.PipelineStageQueries;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRowRole;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineState;
import java.util.List;

/**
 * The run verdict: what a finished set of stage rows says about the run, and whether a dead notification
 * delivery turns an otherwise green run red.
 *
 * <p>Pulled out of {@link PipelineExecutor} because the rule is self-contained - summarize, then walk the notify
 * stages whose failure policy covers the run - and reads cleanly on its own. It touches the store only to
 * resolve each aggregate row's attempt row and the delivery behind it.
 */
final class PipelineRunVerdictService {

    private final PipelineStageQueries stageQueries;
    private final PipelineNotificationStore notifications;

    PipelineRunVerdictService(PipelineStageQueries stageQueries, PipelineNotificationStore notifications) {
        this.stageQueries = stageQueries;
        this.notifications = notifications;
    }

    Verdict summarize(PipelineRun run, PipelineDefinitionSnapshot snapshot, List<PipelineStageRun> stages) {
        PipelineRunStatus status = PipelineState.summarize(stages, false);
        DeadDelivery dead = deadDelivery(run, snapshot, stages, status);
        if (dead == null) {
            return new Verdict(status, null, null);
        }
        String errorCode =
                "NOTIFY_DELIVERY_TIMEOUT".equals(dead.lastError()) ? "NOTIFY_DELIVERY_TIMEOUT" : "NOTIFY_DELIVERY_DEAD";
        return new Verdict(PipelineRunStatus.FAILED, errorCode, dead.lastError());
    }

    /** The first notify delivery that died on a run otherwise green enough to be judged by it. */
    private DeadDelivery deadDelivery(
            PipelineRun run,
            PipelineDefinitionSnapshot snapshot,
            List<PipelineStageRun> stages,
            PipelineRunStatus status) {
        if (!snapshot.deliveryFailureAffectsRun()
                || (status != PipelineRunStatus.SUCCEEDED && status != PipelineRunStatus.PARTIAL)) {
            return null;
        }
        for (PipelineStageRun stage : stages) {
            PipelineStageSnapshot definition = definitionOf(snapshot, stage);
            PipelineStageRun executionStage = attemptOf(run, stage);
            if (definition == null
                    || definition.kind() != PipelineStageKind.NOTIFY
                    || executionStage.notificationDeliveryId() == null) {
                continue;
            }
            PipelineNotificationDelivery delivery = notifications
                    .notification(run.tenantId(), executionStage.notificationDeliveryId())
                    .orElse(null);
            if (delivery != null && delivery.status() == PipelineNotificationStatus.DEAD) {
                return new DeadDelivery(delivery.lastError());
            }
        }
        return null;
    }

    private static PipelineStageSnapshot definitionOf(PipelineDefinitionSnapshot snapshot, PipelineStageRun stage) {
        return snapshot.stages().stream()
                .filter(item -> item.stageKey().equals(stage.stageKey()))
                .findFirst()
                .orElse(null);
    }

    private PipelineStageRun attemptOf(PipelineRun run, PipelineStageRun stage) {
        if (stage.rowRole() != PipelineStageRowRole.AGGREGATE) {
            return stage;
        }
        return stageQueries.stages(run.tenantId(), run.id()).stream()
                .filter(item -> item.rowRole() == PipelineStageRowRole.ATTEMPT
                        && stage.id().equals(item.aggregateStageRunId())
                        && item.currentAttempt() == stage.currentAttempt())
                .findFirst()
                .orElse(stage);
    }

    /** What the run ends as, with the code/message that explain a failure. */
    record Verdict(PipelineRunStatus status, String errorCode, String errorMessage) {}

    private record DeadDelivery(String lastError) {}
}
