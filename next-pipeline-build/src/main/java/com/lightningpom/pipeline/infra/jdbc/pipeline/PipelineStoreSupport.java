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
package com.lightningpom.pipeline.infra.jdbc.pipeline;

import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunCreation;
import com.lightningpom.pipeline.core.pipeline.PipelineRunPage;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRetryRequest;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/** The run group of the pipeline store facade, forwarded to {@link JdbcPipelineRunStore}. */
public class PipelineStoreSupport extends PipelineStageStoreFacade {

    private final JdbcPipelineRunStore runs;

    public PipelineStoreSupport(
            JdbcTemplate jdbc, DatabaseVendor vendor, PlatformTransactionManager transactionManager) {
        super(jdbc, vendor);
        this.runs = new JdbcPipelineRunStore(jdbc, vendor, stages::mirrorAttemptToAggregate);
    }

    /**
     * Closes the finalizer-attack window for this non-final class: a subclass cannot override finalization
     * to resurrect an instance whose constructor refused a dependency.
     */
    @Override
    @SuppressWarnings("removal")
    protected final void finalize() {}

    public Optional<PipelineRun> findRun(UUID tenantId, UUID runId) {
        return runs.findRun(tenantId, runId);
    }

    public Optional<PipelineRun> findRunByIdempotency(UUID tenantId, UUID definitionId, String idempotencyKey) {
        return runs.findRunByIdempotency(tenantId, definitionId, idempotencyKey);
    }

    public Optional<PipelineRun> activeRun(UUID tenantId, UUID definitionId) {
        return runs.activeRun(tenantId, definitionId);
    }

    public PipelineRunCreation createRun(PipelineDefinition definition, PipelineRun requested) {
        return runs.createRun(definition, requested);
    }

    public PipelineRunPage runHistory(UUID tenantId, UUID definitionId, Long beforeRunNo, int limit) {
        return runs.runHistory(tenantId, definitionId, beforeRunNo, limit);
    }

    public PageResult<PipelineRun> runPage(
            UUID tenantId, UUID definitionId, PipelineRunStatus status, Instant from, Instant to, PageRequest page) {
        return runs.runPage(tenantId, definitionId, status, from, to, page);
    }

    public Optional<PipelineRun> findRunGlobally(UUID runId) {
        return runs.findRunGlobally(runId);
    }

    public List<PipelineRun> queuedRuns(Instant now, int limit) {
        return runs.queuedRuns(now, limit);
    }

    public List<PipelineRun> activeRuns(long afterCreatedAtEpochMillis, UUID afterId, int limit) {
        return runs.activeRuns(afterCreatedAtEpochMillis, afterId, limit);
    }

    public int countActiveRuns(UUID tenantId) {
        return runs.countActiveRuns(tenantId);
    }

    public int countActiveRunsByKey(UUID tenantId, String concurrencyKey) {
        return runs.countActiveRunsByKey(tenantId, concurrencyKey);
    }

    public int countActiveRunsByDefinition(UUID tenantId, UUID definitionId) {
        return runs.countActiveRunsByDefinition(tenantId, definitionId);
    }

    public int countAllActiveRuns() {
        return runs.countAllActiveRuns();
    }

    public int countActiveStages(UUID tenantId) {
        return runs.countActiveStages(tenantId);
    }

    public int countActiveStagesByDefinition(UUID tenantId, UUID definitionId) {
        return runs.countActiveStagesByDefinition(tenantId, definitionId);
    }

    public int countAllActiveStages() {
        return runs.countAllActiveStages();
    }

    public boolean claimRun(
            UUID tenantId, UUID runId, long expectedToken, String owner, Instant leaseExpiresAt, Instant now) {
        return runs.claimRun(tenantId, runId, expectedToken, owner, leaseExpiresAt, now);
    }

    public boolean pauseRun(UUID tenantId, UUID runId, long token, Instant now) {
        return runs.pauseRun(tenantId, runId, token, now);
    }

    public boolean resumeRun(UUID tenantId, UUID runId, long token, Instant leaseExpiresAt, Instant now) {
        return runs.resumeRun(tenantId, runId, token, leaseExpiresAt, now);
    }

    public boolean pauseForApproval(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            long token,
            Instant approvalDeadline,
            Instant leaseExpiresAt,
            Instant now) {
        return runs.pauseForApproval(tenantId, runId, stageRunId, token, approvalDeadline, leaseExpiresAt, now);
    }

    public boolean heartbeatRun(
            UUID tenantId, UUID runId, long token, String owner, Instant leaseExpiresAt, Instant now) {
        return runs.heartbeatRun(tenantId, runId, token, owner, leaseExpiresAt, now);
    }

    public boolean reopenRunForStageRetry(
            UUID tenantId,
            UUID runId,
            PipelineRunStatus expectedStatus,
            String owner,
            Instant leaseExpiresAt,
            Instant now) {
        return runs.reopenRunForStageRetry(tenantId, runId, expectedStatus, owner, leaseExpiresAt, now);
    }

    public Optional<PipelineStageRetryRequest> findStageRetryRequest(UUID tenantId, UUID runId, String idempotencyKey) {
        return runs.findStageRetryRequest(tenantId, runId, idempotencyKey);
    }

    public boolean createStageRetryRequest(PipelineStageRetryRequest request) {
        return runs.createStageRetryRequest(request);
    }

    public boolean recoverRun(
            UUID tenantId, UUID runId, long expectedToken, String owner, Instant leaseExpiresAt, Instant now) {
        return runs.recoverRun(tenantId, runId, expectedToken, owner, leaseExpiresAt, now);
    }

    public boolean finishRun(
            UUID tenantId,
            UUID runId,
            long token,
            PipelineRunStatus status,
            String errorCode,
            String errorMessage,
            Instant endedAt) {
        return runs.finishRun(tenantId, runId, token, status, errorCode, errorMessage, endedAt);
    }

    public boolean requestRunCancel(UUID tenantId, UUID runId, Instant deadline, Instant requestedAt) {
        return runs.requestRunCancel(tenantId, runId, deadline, requestedAt);
    }

    public boolean requestRunTimeout(UUID tenantId, UUID runId, Instant deadline, Instant requestedAt) {
        return runs.requestRunTimeout(tenantId, runId, deadline, requestedAt);
    }

    public List<PipelineRun> runsAwaitingCancelAck() {
        return runs.runsAwaitingCancelAck();
    }

    public List<PipelineRun> runsAwaitingCancelAckForAgent(UUID tenantId, UUID agentId) {
        return runs.runsAwaitingCancelAckForAgent(tenantId, agentId);
    }
}
