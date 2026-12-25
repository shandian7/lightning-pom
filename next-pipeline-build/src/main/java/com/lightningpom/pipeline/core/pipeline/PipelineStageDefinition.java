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

import com.lightningpom.core.pipeline.PipelineDependency;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineStageKind;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * One ordered stage in a reusable definition.
 *
 * <p>The 18 flat components are grouped into identity, settings, graph and timing; old accessors delegate.
 */
@SuppressWarnings("PMD.ExcessiveParameterList")
public record PipelineStageDefinition(
        StageDefinitionIdentity identity,
        StageDefinitionConfig settings,
        StageDefinitionGraph graph,
        StageDefinitionTiming timing)
        implements PipelineStageViewSource {

    public PipelineStageDefinition {
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(settings, "settings");
        Objects.requireNonNull(graph, "graph");
        Objects.requireNonNull(timing, "timing");
        Objects.requireNonNull(identity.id(), "id");
        Objects.requireNonNull(identity.tenantId(), "tenantId");
        Objects.requireNonNull(identity.definitionId(), "definitionId");
        Objects.requireNonNull(identity.stageKey(), "stageKey");
        Objects.requireNonNull(identity.kind(), "kind");
        Objects.requireNonNull(settings.config(), "config");
        Objects.requireNonNull(settings.configJson(), "configJson");
        Objects.requireNonNull(settings.failurePolicy(), "failurePolicy");
        Objects.requireNonNull(settings.runIf(), "runIf");
        Objects.requireNonNull(timing.createdAt(), "createdAt");
        Objects.requireNonNull(timing.updatedAt(), "updatedAt");
        graph = new StageDefinitionGraph(
                graph.dependsOn() == null ? List.of() : List.copyOf(graph.dependsOn()),
                graph.orchestration() == null ? PipelineStageOrchestration.empty() : graph.orchestration());
    }

    public PipelineStageDefinition(
            UUID id,
            UUID tenantId,
            UUID definitionId,
            String stageKey,
            PipelineStageKind kind,
            int positionIndex,
            int configVersion,
            PipelineStageConfig config,
            String configJson,
            PipelineFailurePolicy failurePolicy,
            PipelineRunIf runIf,
            int timeoutSeconds,
            boolean enabled,
            String parallelGroup,
            Instant createdAt,
            Instant updatedAt) {
        this(
                id,
                tenantId,
                definitionId,
                stageKey,
                kind,
                positionIndex,
                configVersion,
                config,
                configJson,
                failurePolicy,
                runIf,
                timeoutSeconds,
                enabled,
                parallelGroup,
                createdAt,
                updatedAt,
                List.of(),
                PipelineStageOrchestration.empty());
    }

    public PipelineStageDefinition(
            UUID id,
            UUID tenantId,
            UUID definitionId,
            String stageKey,
            PipelineStageKind kind,
            int positionIndex,
            int configVersion,
            PipelineStageConfig config,
            String configJson,
            PipelineFailurePolicy failurePolicy,
            PipelineRunIf runIf,
            int timeoutSeconds,
            boolean enabled,
            String parallelGroup,
            Instant createdAt,
            Instant updatedAt,
            List<PipelineDependency> dependsOn,
            PipelineStageOrchestration orchestration) {
        this(
                new StageDefinitionIdentity(id, tenantId, definitionId, stageKey, kind, positionIndex, configVersion),
                new StageDefinitionConfig(
                        config, configJson, failurePolicy, runIf, timeoutSeconds, enabled, parallelGroup),
                new StageDefinitionGraph(dependsOn, orchestration),
                new StageDefinitionTiming(createdAt, updatedAt));
    }

    public UUID id() {
        return identity.id();
    }

    public UUID tenantId() {
        return identity.tenantId();
    }

    public UUID definitionId() {
        return identity.definitionId();
    }

    @Override
    public String stageKey() {
        return identity.stageKey();
    }

    @Override
    public PipelineStageKind kind() {
        return identity.kind();
    }

    @Override
    public int positionIndex() {
        return identity.positionIndex();
    }

    @Override
    public int configVersion() {
        return identity.configVersion();
    }

    @Override
    public PipelineStageConfig config() {
        return settings.config();
    }

    @Override
    public String configJson() {
        return settings.configJson();
    }

    @Override
    public PipelineFailurePolicy failurePolicy() {
        return settings.failurePolicy();
    }

    @Override
    public PipelineRunIf runIf() {
        return settings.runIf();
    }

    @Override
    public int timeoutSeconds() {
        return settings.timeoutSeconds();
    }

    @Override
    public boolean enabled() {
        return settings.enabled();
    }

    @Override
    public String parallelGroup() {
        return settings.parallelGroup();
    }

    public Instant createdAt() {
        return timing.createdAt();
    }

    public Instant updatedAt() {
        return timing.updatedAt();
    }

    @Override
    public List<PipelineDependency> dependsOn() {
        return graph.dependsOn();
    }

    @Override
    public PipelineStageOrchestration orchestration() {
        return graph.orchestration();
    }
}
