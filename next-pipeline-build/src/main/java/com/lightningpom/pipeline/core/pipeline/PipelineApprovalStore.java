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
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Tenant-scoped approval request persistence. */
public interface PipelineApprovalStore {

    Optional<PipelineApproval> find(UUID tenantId, UUID stageRunId);

    Optional<PipelineApproval> findById(UUID tenantId, UUID approvalId);

    List<PipelineApproval> due(Instant now, int limit);

    void create(PipelineApproval approval, long runToken);

    List<PipelineApprovalVote> votes(UUID tenantId, UUID approvalId);

    Optional<PipelineApprovalVote> findVote(UUID tenantId, UUID approvalId, UUID approverId);

    boolean castVote(PipelineApprovalVote vote);

    boolean decide(
            UUID tenantId,
            UUID stageRunId,
            PipelineApprovalStatus expected,
            PipelineApprovalStatus decision,
            String decidedBy,
            String comment,
            Instant now,
            long runToken);
}
