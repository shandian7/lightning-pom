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

import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.alert.AlertChannelStore;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.pipeline.client.ScriptStore;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Snapshot, per-kind config and runtime-reference validation for {@link PipelineValidator}. Field-shape
 * rules live in {@link PipelineStageShapeRules}, per-kind allow-lists in {@link PipelineKindFieldRules}
 * and release-specific checks in {@link PipelineReleaseConfigRules}; this class owns orchestration and
 * the store-backed reference checks.
 */
final class PipelineStageRules {

    private final BuildConfigStore builds;
    private final GitRepositoryStore repositories;
    private final ScriptStore scripts;
    private final AlertChannelStore channels;
    private final AgentStore agents;
    private final PipelineReleaseConfigRules releaseRules;
    private final PipelineScriptFieldRules scriptFieldRules;

    PipelineStageRules(
            BuildConfigStore builds,
            GitRepositoryStore repositories,
            ScriptStore scripts,
            AlertChannelStore channels,
            AgentStore agents,
            AssetStore assets) {
        this.builds = builds;
        this.repositories = repositories;
        this.scripts = scripts;
        this.channels = channels;
        this.agents = agents;
        this.releaseRules = new PipelineReleaseConfigRules(scripts, agents);
        this.scriptFieldRules = new PipelineScriptFieldRules(assets);
    }

    void validate(TenantId tenant, List<PipelineStageSnapshot> stages) {
        List<PipelineStageSnapshot> ordered = PipelineStageShapeRules.orderedNonEmpty(stages);
        Set<String> keys = new HashSet<>();
        Set<Integer> positions = new HashSet<>();
        Map<String, PipelineStageSnapshot> prior = new java.util.HashMap<>();
        for (PipelineStageSnapshot stage : ordered) {
            PipelineStageShapeRules.checkShape(stage, stage == ordered.getFirst(), keys, positions);
            PipelineStageChecks.validateTimeout(stage);
            validateConfig(tenant, stage, prior);
            prior.put(stage.stageKey(), stage);
        }
        PipelineStageShapeRules.validateParallelGroups(ordered);
    }

    void validateKindFields(PipelineStageKind kind, PipelineStageConfig config) {
        PipelineKindFieldRules.validate(kind, config);
    }

    public void validateRuntimeReferences(
            TenantId tenant, PipelineStageSnapshot stage, Map<String, PipelineStageSnapshot> prior) {
        if (stage == null) {
            throw new StageRefInvalidException("stage is required");
        }
        PipelineStageChecks.validateTimeout(stage);
        validateConfig(tenant, stage, prior);
    }

    void validateConfig(TenantId tenant, PipelineStageSnapshot stage, Map<String, PipelineStageSnapshot> prior) {
        PipelineStageConfig config = stage.config();
        if (config == null) {
            throw new StageRefInvalidException("stage config is required");
        }
        validateKindFields(stage.kind(), config);
        switch (stage.kind()) {
            case BUILD -> validateBuildConfig(tenant, config);
            case SCRIPT -> validateScriptConfig(tenant, config);
            case RELEASE -> releaseRules.validate(tenant, stage, config, prior);
            case NOTIFY -> validateNotifyConfig(tenant, config);
            case PIPELINE -> throw new StageRefInvalidException("PIPELINE requires formatVersion 2");
            case APPROVAL -> validateApprovalConfig(stage, config);
        }
    }

    private void validateBuildConfig(TenantId tenant, PipelineStageConfig config) {
        if (config.buildConfigId() == null) {
            throw new StageRefInvalidException("BUILD references a missing build configuration or repository");
        }
        var build = builds.find(tenant, config.buildConfigId());
        if (build.isEmpty()
                || repositories.find(tenant, build.orElseThrow().repositoryId()).isEmpty()) {
            throw new StageRefInvalidException("BUILD references a missing build configuration or repository");
        }
    }

    private void validateScriptConfig(TenantId tenant, PipelineStageConfig config) {
        if (config.scriptId() == null || scripts.find(tenant, config.scriptId()).isEmpty()) {
            throw new StageRefInvalidException("SCRIPT references a missing script");
        }
        requireScriptAgents(tenant, config);
        scriptFieldRules.validateFields(tenant, config);
    }

    private void requireScriptAgents(TenantId tenant, PipelineStageConfig config) {
        if ((config.agentId() == null) == config.agentIds().isEmpty()) {
            throw new StageRefInvalidException("SCRIPT needs exactly one of agentId or agentIds");
        }
        List<UUID> agents = config.agents();
        if (agents.isEmpty() || agents.size() > 100 || new HashSet<>(agents).size() != agents.size()) {
            throw new StageRefInvalidException("SCRIPT agentIds needs 1 to 100 distinct agents");
        }
        for (UUID agent : agents) {
            StageAgentReference.require(this.agents, tenant, agent);
        }
    }

    private void validateNotifyConfig(TenantId tenant, PipelineStageConfig config) {
        if (config.channelId() == null
                || channels.find(tenant, config.channelId()).isEmpty()) {
            throw new StageRefInvalidException("NOTIFY references a missing channel");
        }
        if (!Set.of("PIPELINE_RUN_RESULT", "PIPELINE_RUN_FAILED").contains(config.templateId())) {
            throw new StageRefInvalidException("NOTIFY templateId is not a platform template");
        }
        for (String key : config.variables().keySet()) {
            if (!Set.of("pipelineName", "runNo", "status", "failedStage").contains(key)) {
                throw new StageRefInvalidException("NOTIFY variable is not on the template whitelist: " + key);
            }
        }
    }

    private void validateApprovalConfig(PipelineStageSnapshot stage, PipelineStageConfig config) {
        if (config.approverIds().isEmpty()
                || config.approverIds().size() > 20
                || new HashSet<>(config.approverIds()).size()
                        != config.approverIds().size()
                || config.approvalTimeoutSeconds() == null
                || config.approvalTimeoutSeconds() < 1
                || config.approvalTimeoutSeconds() > 86400
                || !"FAIL".equals(config.approvalTimeoutAction())
                || stage.timeoutSeconds() != config.approvalTimeoutSeconds()) {
            throw new StageRefInvalidException("APPROVAL needs distinct approvers and a matching timeout");
        }
    }
}
