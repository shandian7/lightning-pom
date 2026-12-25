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

/**
 * Artifact collection and the upstream-to-stage mapping the release plan reads back.
 *
 * <p>One facet of {@link PipelineStore}. New code depends on the facet it uses instead of the aggregate
 * facade, so a read-only collaborator cannot accidentally write and a test can fake the three methods it
 * calls rather than all eighty-five.
 */
public interface PipelineArtifactStore {

    void createUpstreamArtifact(PipelineStageUpstreamArtifact link, long runToken);

    void createMappedArtifact(
            UUID tenantId, UUID runId, UUID stageRunId, UUID upstreamStageRunId, UUID artifactIndexId, Instant at);

    boolean setReleaseBatchIds(UUID tenantId, UUID stageRunId, long runToken, List<UUID> batchIds, Instant at);

    List<UUID> releaseBatchIds(UUID tenantId, UUID stageRunId);

    void createArtifact(PipelineArtifactIndex artifact, long runToken);

    List<PipelineArtifactIndex> artifacts(UUID tenantId, UUID runId);

    List<PipelineArtifactIndex> artifactsForStage(UUID tenantId, UUID runId, UUID stageRunId, Integer attempt);

    Optional<PipelineArtifactIndex> artifact(UUID tenantId, UUID artifactId);
}
