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
package com.lightningpom.pipeline.core.pipeline;

import java.time.Instant;
import java.util.UUID;

/**
 * Stage writes: creation, queueing, timing, graph/output state, links and cancellation acknowledgements.
 *
 * <p>One facet of {@link PipelineStore}. New code depends on the facet it uses instead of the aggregate
 * facade, so a read-only collaborator cannot accidentally write and a test can fake the three methods it
 * calls rather than all eighty-five.
 */
public interface PipelineStageWriter {

    void createStage(PipelineStageRun stage, long runToken);

    boolean startStage(UUID tenantId, UUID stageRunId, long runToken, Instant startedAt, Instant deadline);

    boolean queueStage(
            UUID tenantId,
            UUID stageRunId,
            PipelineQueueState state,
            Instant queuedAt,
            Instant expiresAt,
            String claimToken,
            Instant claimExpiresAt,
            Instant now);

    boolean waitStageApproval(
            UUID tenantId, UUID runId, UUID stageRunId, long token, Instant approvalDeadline, Instant now);

    boolean requestStageTimeout(UUID tenantId, UUID stageRunId, String ackToken, Instant now);

    boolean updateStageAggregate(
            UUID tenantId,
            UUID aggregateStageRunId,
            PipelineStageStatus status,
            String errorCode,
            String errorMessage,
            String reason,
            int currentAttempt,
            Instant nextRetryAt,
            String lastFailureCode,
            String outputsJson,
            Instant endedAt,
            Instant now);

    boolean setStageGraphState(UUID tenantId, UUID stageRunId, String conditionResult, String joinResult, Instant now);

    boolean setStageInstancePlan(UUID tenantId, UUID stageRunId, String instancePlanJson, Instant now);

    boolean setStageOutputs(UUID tenantId, UUID stageRunId, String outputsJson, Instant now);

    boolean setStageOutputsIfActive(
            UUID tenantId, UUID runId, UUID stageRunId, long runToken, String outputsJson, Instant now);

    boolean linkStageSubRun(UUID tenantId, UUID stageRunId, long runToken, UUID subRunId, Instant at);

    boolean finishStage(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            long runToken,
            PipelineStageStatus status,
            String errorCode,
            String errorMessage,
            String reason,
            Instant endedAt);

    boolean linkStage(
            UUID tenantId,
            UUID stageRunId,
            long runToken,
            UUID buildRunId,
            UUID releaseBatchId,
            UUID scriptRunId,
            UUID commandRunId,
            UUID notificationDeliveryId,
            UUID runnerId,
            UUID upstreamStageRunId,
            Instant at);

    boolean requestStageCancel(UUID tenantId, UUID stageRunId, String ackToken, Instant requestedAt);

    boolean acknowledgeStageCancel(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            int attempt,
            String ackToken,
            PipelineCancelResult result,
            boolean descendantsExited,
            boolean releasePartial,
            Instant at);
}
