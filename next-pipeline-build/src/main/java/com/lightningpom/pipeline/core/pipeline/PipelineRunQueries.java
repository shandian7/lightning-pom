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

import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Run reads and capacity counts: history, active/queued work and cancellation acknowledgement sweeps.
 *
 * <p>One facet of {@link PipelineStore}. New code depends on the facet it uses instead of the aggregate
 * facade, so a read-only collaborator cannot accidentally write and a test can fake the three methods it
 * calls rather than all eighty-five.
 */
public interface PipelineRunQueries {

    Optional<PipelineRun> findRun(UUID tenantId, UUID runId);

    Optional<PipelineRun> findRunGlobally(UUID runId);

    Optional<PipelineRun> findRunByIdempotency(UUID tenantId, UUID definitionId, String idempotencyKey);

    Optional<PipelineRun> activeRun(UUID tenantId, UUID definitionId);

    PipelineRunPage runHistory(UUID tenantId, UUID definitionId, Long beforeRunNo, int limit);

    /**
     * Tenant-wide run listing with the v2 filters. The {@code from}/{@code to} window is applied to the
     * run's creation time, which every row carries, so a QUEUED run is not silently excluded.
     */
    PageResult<PipelineRun> runPage(
            UUID tenantId, UUID definitionId, PipelineRunStatus status, Instant from, Instant to, PageRequest page);

    List<PipelineRun> activeRuns(long afterCreatedAtEpochMillis, UUID afterId, int limit);

    List<PipelineRun> queuedRuns(Instant now, int limit);

    int countActiveRuns(UUID tenantId);

    int countActiveRunsByKey(UUID tenantId, String concurrencyKey);

    int countActiveRunsByDefinition(UUID tenantId, UUID definitionId);

    int countAllActiveRuns();

    int countActiveStages(UUID tenantId);

    int countActiveStagesByDefinition(UUID tenantId, UUID definitionId);

    int countAllActiveStages();

    List<PipelineRun> runsAwaitingCancelAck();

    List<PipelineRun> runsAwaitingCancelAckForAgent(UUID tenantId, UUID agentId);
}
