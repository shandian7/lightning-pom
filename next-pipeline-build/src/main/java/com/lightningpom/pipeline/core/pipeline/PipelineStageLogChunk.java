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

/** Immutable NDJSON log chunk; seqStart is unique within one stage run. */
public record PipelineStageLogChunk(
        UUID id,
        UUID tenantId,
        UUID runId,
        UUID stageRunId,
        long seqStart,
        long seqEnd,
        String encoding,
        String content,
        long bytes,
        Instant createdAt,
        int attempt) {

    public PipelineStageLogChunk {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(stageRunId, "stageRunId");
        Objects.requireNonNull(encoding, "encoding");
        Objects.requireNonNull(content, "content");
        Objects.requireNonNull(createdAt, "createdAt");
        if (seqStart < 1 || seqEnd < seqStart) {
            throw new IllegalArgumentException("log chunk sequence must be positive and ordered");
        }
        if (attempt < 1) {
            throw new IllegalArgumentException("log chunk attempt must be positive");
        }
    }

    public PipelineStageLogChunk(
            UUID id,
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            long seqStart,
            long seqEnd,
            String encoding,
            String content,
            long bytes,
            Instant createdAt) {
        this(id, tenantId, runId, stageRunId, seqStart, seqEnd, encoding, content, bytes, createdAt, 1);
    }
}
