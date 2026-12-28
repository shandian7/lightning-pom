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
package com.lightningpom.pipeline.infra.jdbc.pipeline;

import com.lightningpom.pipeline.core.pipeline.PipelineArtifactIndex;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineNotificationDelivery;
import com.lightningpom.pipeline.core.pipeline.PipelineStageUpstreamArtifact;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

/** The definition and artifact group of the pipeline store facade, forwarded to the two owning stores. */
public abstract class PipelineDefinitionStoreSupport {

    protected static final ObjectMapper MAPPER = new ObjectMapper();

    protected final JdbcPipelineDefinitionsStore definitions;
    protected final JdbcPipelineArtifactNotificationStore artifacts;

    protected PipelineDefinitionStoreSupport(JdbcTemplate jdbc) {
        this.definitions = new JdbcPipelineDefinitionsStore(jdbc);
        this.artifacts = new JdbcPipelineArtifactNotificationStore(jdbc, MAPPER);
    }

    public Optional<PipelineDefinition> findDefinition(UUID tenantId, UUID definitionId) {
        return definitions.findDefinition(tenantId, definitionId);
    }

    public Optional<PipelineDefinition> findDefinitionIncludingDeleted(UUID tenantId, UUID definitionId) {
        return definitions.findDefinitionIncludingDeleted(tenantId, definitionId);
    }

    public Optional<PipelineDefinition> findDefinitionByName(UUID tenantId, String name) {
        return definitions.findDefinitionByName(tenantId, name);
    }

    public List<PipelineDefinition> definitions(
            UUID tenantId, String name, Boolean enabled, Integer formatVersion, int limit, long offset) {
        return definitions.definitions(tenantId, name, enabled, formatVersion, limit, offset);
    }

    public int countDefinitions(UUID tenantId, String name, Boolean enabled, Integer formatVersion) {
        return definitions.countDefinitions(tenantId, name, enabled, formatVersion);
    }

    public void createDefinition(PipelineDefinition definition) {
        definitions.createDefinition(definition);
    }

    public boolean updateDefinition(PipelineDefinition definition) {
        return definitions.updateDefinition(definition);
    }

    public boolean setDefinitionEnabled(UUID tenantId, UUID definitionId, boolean enabled, Instant at) {
        return definitions.setDefinitionEnabled(tenantId, definitionId, enabled, at);
    }

    public boolean softDeleteDefinition(UUID tenantId, UUID definitionId, Instant at) {
        return definitions.softDeleteDefinition(tenantId, definitionId, at);
    }

    public void createUpstreamArtifact(PipelineStageUpstreamArtifact link, long runToken) {
        artifacts.createUpstreamArtifact(link, runToken);
    }

    public void createMappedArtifact(
            UUID tenantId, UUID runId, UUID stageRunId, UUID upstreamStageRunId, UUID artifactIndexId, Instant at) {
        artifacts.createMappedArtifact(tenantId, runId, stageRunId, upstreamStageRunId, artifactIndexId, at);
    }

    public boolean setReleaseBatchIds(UUID tenantId, UUID stageRunId, long runToken, List<UUID> batchIds, Instant at) {
        return artifacts.setReleaseBatchIds(tenantId, stageRunId, runToken, batchIds, at);
    }

    public List<UUID> releaseBatchIds(UUID tenantId, UUID stageRunId) {
        return artifacts.releaseBatchIds(tenantId, stageRunId);
    }

    public void createArtifact(PipelineArtifactIndex artifact, long runToken) {
        artifacts.createArtifact(artifact, runToken);
    }

    public List<PipelineArtifactIndex> artifacts(UUID tenantId, UUID runId) {
        return artifacts.artifacts(tenantId, runId);
    }

    public List<PipelineArtifactIndex> artifactsForStage(UUID tenantId, UUID runId, UUID stageRunId, Integer attempt) {
        return artifacts.artifactsForStage(tenantId, runId, stageRunId, attempt);
    }

    public Optional<PipelineArtifactIndex> artifact(UUID tenantId, UUID artifactId) {
        return artifacts.artifact(tenantId, artifactId);
    }

    public void createNotification(PipelineNotificationDelivery delivery, long runToken) {
        artifacts.createNotification(delivery, runToken);
    }

    public boolean claimNotification(
            UUID tenantId, UUID deliveryId, Instant seenNextAttemptAt, Instant leaseUntil, long runToken) {
        return artifacts.claimNotification(tenantId, deliveryId, seenNextAttemptAt, leaseUntil, runToken);
    }

    public boolean markNotificationSendStarted(
            UUID tenantId,
            UUID deliveryId,
            Instant expectedNextAttemptAt,
            int expectedAttempts,
            Instant startedAt,
            long runToken) {
        return artifacts.markNotificationSendStarted(
                tenantId, deliveryId, expectedNextAttemptAt, expectedAttempts, startedAt, runToken);
    }

    public Optional<PipelineNotificationDelivery> notification(UUID tenantId, UUID deliveryId) {
        return artifacts.notification(tenantId, deliveryId);
    }

    public List<PipelineNotificationDelivery> dueNotifications(Instant now, int limit) {
        return artifacts.dueNotifications(now, limit);
    }

    public boolean updateNotification(PipelineNotificationDelivery delivery, long runToken) {
        return artifacts.updateNotification(delivery, runToken);
    }

    public boolean updateNotification(
            PipelineNotificationDelivery delivery, long runToken, Instant expectedNextAttemptAt, int expectedAttempts) {
        return artifacts.updateNotification(delivery, runToken, expectedNextAttemptAt, expectedAttempts);
    }

    public boolean updateNotificationAfterCancel(
            PipelineNotificationDelivery delivery, long runToken, Instant expectedNextAttemptAt, int expectedAttempts) {
        return artifacts.updateNotificationAfterCancel(delivery, runToken, expectedNextAttemptAt, expectedAttempts);
    }
}
