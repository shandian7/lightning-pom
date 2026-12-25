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
import java.util.Objects;
import java.util.UUID;

/** One immutable vote cast by one configured pipeline approver. */
public record PipelineApprovalVote(
        UUID tenantId, UUID approvalId, UUID approverId, Decision decision, String comment, Instant decidedAt) {
    public PipelineApprovalVote {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(approvalId, "approvalId");
        Objects.requireNonNull(approverId, "approverId");
        Objects.requireNonNull(decision, "decision");
        Objects.requireNonNull(decidedAt, "decidedAt");
        if (comment != null && comment.length() > 512) {
            throw new IllegalArgumentException("approval vote comment is at most 512 characters");
        }
    }

    public enum Decision {
        APPROVE,
        REJECT
    }
}
