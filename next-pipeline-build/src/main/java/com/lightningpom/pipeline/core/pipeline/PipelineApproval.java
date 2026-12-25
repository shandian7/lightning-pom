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
import java.util.Objects;
import java.util.UUID;

/** One approval request for one stage run. */
public record PipelineApproval(
        UUID id,
        UUID tenantId,
        UUID stageRunId,
        PipelineApprovalStatus status,
        Instant requestedAt,
        Instant deadlineAt,
        List<UUID> approverIds,
        Instant decidedAt,
        String decidedBy,
        String comment) {

    public PipelineApproval {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(stageRunId, "stageRunId");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(requestedAt, "requestedAt");
        Objects.requireNonNull(deadlineAt, "deadlineAt");
        approverIds = approverIds == null ? List.of() : List.copyOf(approverIds);
    }
}
