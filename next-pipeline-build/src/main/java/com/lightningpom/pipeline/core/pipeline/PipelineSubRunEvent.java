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

/** Durable asynchronous child-run completion event. */
public record PipelineSubRunEvent(
        UUID tenantId,
        UUID id,
        UUID parentRunId,
        UUID parentStageRunId,
        UUID subRunId,
        State state,
        String payloadJson,
        String claimToken,
        Instant claimExpiresAt,
        Instant appliedAt,
        Instant createdAt) {

    public enum State {
        PENDING,
        CLAIMED,
        APPLIED,
        FAILED
    }

    public PipelineSubRunEvent {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(parentRunId, "parentRunId");
        Objects.requireNonNull(parentStageRunId, "parentStageRunId");
        Objects.requireNonNull(subRunId, "subRunId");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(createdAt, "createdAt");
        payloadJson = payloadJson == null ? "{}" : payloadJson;
    }
}
