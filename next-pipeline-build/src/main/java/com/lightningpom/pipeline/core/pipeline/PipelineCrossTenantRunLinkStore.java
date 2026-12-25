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

/** Persistence for cross-tenant lineage and asynchronous child-result delivery. */
public interface PipelineCrossTenantRunLinkStore {

    PipelineCrossTenantRunLink link(PipelineCrossTenantRunLink link);

    Optional<PipelineCrossTenantRunLink> find(UUID parentTenantId, UUID parentRunId, UUID parentStageRunId);

    Optional<PipelineCrossTenantRunLink> findByChild(UUID childTenantId, UUID childRunId);

    List<PipelineCrossTenantRunLink> linksByParent(UUID parentTenantId, UUID parentRunId);

    List<PipelineCrossTenantRunLink> due(Instant now, int limit);

    boolean claim(
            UUID parentTenantId, UUID parentRunId, UUID parentStageRunId, String token, Instant expiresAt, Instant now);

    boolean retry(
            UUID parentTenantId,
            UUID parentRunId,
            UUID parentStageRunId,
            String token,
            String lastError,
            Instant nextAttemptAt,
            Instant now);

    boolean applied(UUID parentTenantId, UUID parentRunId, UUID parentStageRunId, String token, Instant now);

    boolean failed(
            UUID parentTenantId, UUID parentRunId, UUID parentStageRunId, String token, String lastError, Instant now);

    boolean markApplied(UUID parentTenantId, UUID parentRunId, UUID parentStageRunId, Instant now);
}
