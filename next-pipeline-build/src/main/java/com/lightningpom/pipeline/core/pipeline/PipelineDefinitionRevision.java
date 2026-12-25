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

/** One immutable definition snapshot retained for audit, restore and explicit sub-pipeline calls. */
public record PipelineDefinitionRevision(
        UUID tenantId,
        UUID definitionId,
        int version,
        String definitionJson,
        String changeSummary,
        String createdBy,
        Instant createdAt) {

    public PipelineDefinitionRevision {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(definitionId, "definitionId");
        Objects.requireNonNull(definitionJson, "definitionJson");
        Objects.requireNonNull(createdBy, "createdBy");
        Objects.requireNonNull(createdAt, "createdAt");
        if (version < 1) {
            throw new IllegalArgumentException("revision version must be positive");
        }
        if (changeSummary != null && changeSummary.length() > 400) {
            throw new IllegalArgumentException("revision changeSummary is at most 400 characters");
        }
    }
}
