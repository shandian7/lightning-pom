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

/** Immutable reference from a parent stage to an artifact owned by a cross-tenant child run. */
public record PipelineCrossTenantArtifactLink(
        UUID id,
        UUID runLinkId,
        UUID parentTenantId,
        UUID parentRunId,
        UUID parentStageRunId,
        UUID childTenantId,
        UUID childRunId,
        UUID childStageRunId,
        UUID artifactIndexId,
        Instant createdAt) {

    public PipelineCrossTenantArtifactLink {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(runLinkId, "runLinkId");
        Objects.requireNonNull(parentTenantId, "parentTenantId");
        Objects.requireNonNull(parentRunId, "parentRunId");
        Objects.requireNonNull(parentStageRunId, "parentStageRunId");
        Objects.requireNonNull(childTenantId, "childTenantId");
        Objects.requireNonNull(childRunId, "childRunId");
        Objects.requireNonNull(childStageRunId, "childStageRunId");
        Objects.requireNonNull(artifactIndexId, "artifactIndexId");
        Objects.requireNonNull(createdAt, "createdAt");
        if (parentTenantId.equals(childTenantId)) {
            throw new IllegalArgumentException("a cross-tenant artifact link must span two tenants");
        }
    }
}
