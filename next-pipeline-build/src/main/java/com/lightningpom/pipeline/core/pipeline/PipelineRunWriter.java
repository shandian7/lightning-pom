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

import com.lightningpom.core.pipeline.PipelineRunStatus;
import java.time.Instant;
import java.util.UUID;

/**
 * Run writes: admission, leases, cancellation requests, terminal verdicts and the retry reopen.
 *
 * <p>One facet of {@link PipelineStore}. New code depends on the facet it uses instead of the aggregate
 * facade, so a read-only collaborator cannot accidentally write and a test can fake the three methods it
 * calls rather than all eighty-five.
 */
public interface PipelineRunWriter {

    /** Allocates the run number and inserts the run in the caller's transaction. */
    PipelineRunCreation createRun(PipelineDefinition definition, PipelineRun requested);

    boolean claimRun(UUID tenantId, UUID runId, long expectedToken, String owner, Instant leaseExpiresAt, Instant now);

    boolean pauseRun(UUID tenantId, UUID runId, long token, Instant now);

    boolean resumeRun(UUID tenantId, UUID runId, long token, Instant leaseExpiresAt, Instant now);

    boolean pauseForApproval(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            long token,
            Instant approvalDeadline,
            Instant leaseExpiresAt,
            Instant now);

    boolean heartbeatRun(UUID tenantId, UUID runId, long token, String owner, Instant leaseExpiresAt, Instant now);

    boolean reopenRunForStageRetry(
            UUID tenantId,
            UUID runId,
            PipelineRunStatus expectedStatus,
            String owner,
            Instant leaseExpiresAt,
            Instant now);

    /** Fencing CAS used by the reconciler to take over a stale active run. */
    boolean recoverRun(
            UUID tenantId, UUID runId, long expectedToken, String owner, Instant leaseExpiresAt, Instant now);

    boolean finishRun(
            UUID tenantId,
            UUID runId,
            long token,
            PipelineRunStatus status,
            String errorCode,
            String errorMessage,
            Instant endedAt);

    boolean requestRunCancel(UUID tenantId, UUID runId, Instant deadline, Instant requestedAt);

    boolean requestRunTimeout(UUID tenantId, UUID runId, Instant deadline, Instant requestedAt);

    boolean setRunOutputs(UUID tenantId, UUID runId, String outputsJson, Instant now);

    /**
     * Records a cancellation confirmation that arrived after the platform wrote the run off. It writes the
     * acknowledgement fields and never a stage or run status: the terminal verdict stands, the machine's answer
     * is added to it. Returns false when there is no terminal run/stage to attach the answer to.
     */
    boolean recordLateCancelAck(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            int attempt,
            String ackToken,
            PipelineCancelResult result,
            Instant at);
}
