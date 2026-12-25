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

import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** A versioned, tenant-local set of reusable pipeline stage snapshots. */
public record PipelineTemplate(
        UUID id,
        UUID tenantId,
        String name,
        String description,
        long templateVersion,
        List<PipelineStageSnapshot> stages,
        String createdBy,
        String updatedBy,
        Instant createdAt,
        Instant updatedAt,
        Instant deletedAt,
        PipelineDefinitionOptions options) {

    public PipelineTemplate {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(name, "name");
        description = description == null ? "" : description;
        stages = stages == null ? List.of() : List.copyOf(stages);
        options = options == null ? PipelineDefinitionOptions.v1Defaults() : options;
        Objects.requireNonNull(createdBy, "createdBy");
        Objects.requireNonNull(updatedBy, "updatedBy");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
        if (templateVersion < 1) {
            throw new IllegalArgumentException("templateVersion must be at least 1");
        }
    }

    public PipelineTemplate(
            UUID id,
            UUID tenantId,
            String name,
            String description,
            long templateVersion,
            List<PipelineStageSnapshot> stages,
            String createdBy,
            String updatedBy,
            Instant createdAt,
            Instant updatedAt,
            Instant deletedAt) {
        this(
                id,
                tenantId,
                name,
                description,
                templateVersion,
                stages,
                createdBy,
                updatedBy,
                createdAt,
                updatedAt,
                deletedAt,
                PipelineDefinitionOptions.v1Defaults());
    }
}
