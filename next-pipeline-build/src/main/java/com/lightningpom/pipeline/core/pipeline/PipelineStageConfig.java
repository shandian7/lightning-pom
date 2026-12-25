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

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.lightningpom.core.pipeline.PipelineReleaseTargetConfig;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Typed, immutable form of a stage's config_json.
 *
 * <p>The 17 flat components are grouped into targets, environment, upstream, notify and approval; old
 * accessors delegate and the 17-arg constructor stays for the factory methods and existing callers.
 */
@SuppressWarnings("PMD.ExcessiveParameterList")
public record PipelineStageConfig(
        @JsonUnwrapped StageConfigTargets targetGroup,
        @JsonUnwrapped StageConfigEnvironment envGroup,
        @JsonUnwrapped StageConfigUpstream upstream,
        @JsonUnwrapped StageConfigNotify notification,
        @JsonUnwrapped StageConfigApproval approval) {

    public PipelineStageConfig {
        Objects.requireNonNull(targetGroup, "targets");
        Objects.requireNonNull(envGroup, "environment");
        Objects.requireNonNull(upstream, "upstream");
        Objects.requireNonNull(notification, "notify");
        Objects.requireNonNull(approval, "approval");
        targetGroup = new StageConfigTargets(
                targetGroup.buildConfigId(),
                targetGroup.scriptId(),
                targetGroup.agentId(),
                targetGroup.agentIds() == null ? List.of() : List.copyOf(targetGroup.agentIds()));
        envGroup = new StageConfigEnvironment(
                envGroup.variables() == null ? Map.of() : new TreeMap<>(envGroup.variables()),
                envGroup.secretRefs() == null ? Map.of() : new TreeMap<>(envGroup.secretRefs()),
                envGroup.environment() == null ? Map.of() : new TreeMap<>(envGroup.environment()));
        upstream = new StageConfigUpstream(
                upstream.upstreamStageKey(),
                upstream.upstreamStageKeys() == null ? List.of() : List.copyOf(upstream.upstreamStageKeys()),
                upstream.targets() == null ? List.of() : List.copyOf(upstream.targets()),
                upstream.preScriptId(),
                upstream.postScriptId());
        approval = new StageConfigApproval(
                approval.approverIds() == null ? List.of() : List.copyOf(approval.approverIds()),
                approval.approvalTimeoutSeconds(),
                approval.approvalTimeoutAction());
    }

    public PipelineStageConfig(
            UUID buildConfigId,
            UUID scriptId,
            UUID agentId,
            List<UUID> agentIds,
            Map<String, String> variables,
            Map<String, String> secretRefs,
            Map<String, String> environment,
            String upstreamStageKey,
            List<String> upstreamStageKeys,
            List<PipelineReleaseTargetConfig> targets,
            UUID preScriptId,
            UUID postScriptId,
            UUID channelId,
            String templateId,
            List<UUID> approverIds,
            Integer approvalTimeoutSeconds,
            String approvalTimeoutAction) {
        this(
                new StageConfigTargets(buildConfigId, scriptId, agentId, agentIds),
                new StageConfigEnvironment(variables, secretRefs, environment),
                new StageConfigUpstream(upstreamStageKey, upstreamStageKeys, targets, preScriptId, postScriptId),
                new StageConfigNotify(channelId, templateId),
                new StageConfigApproval(approverIds, approvalTimeoutSeconds, approvalTimeoutAction));
    }

    public UUID buildConfigId() {
        return targetGroup.buildConfigId();
    }

    public UUID scriptId() {
        return targetGroup.scriptId();
    }

    public UUID agentId() {
        return targetGroup.agentId();
    }

    public List<UUID> agentIds() {
        return targetGroup.agentIds();
    }

    public Map<String, String> variables() {
        return envGroup.variables();
    }

    public Map<String, String> secretRefs() {
        return envGroup.secretRefs();
    }

    public Map<String, String> environment() {
        return envGroup.environment();
    }

    public String upstreamStageKey() {
        return upstream.upstreamStageKey();
    }

    public List<String> upstreamStageKeys() {
        return upstream.upstreamStageKeys();
    }

    public List<PipelineReleaseTargetConfig> targets() {
        return upstream.targets();
    }

    public UUID preScriptId() {
        return upstream.preScriptId();
    }

    public UUID postScriptId() {
        return upstream.postScriptId();
    }

    public UUID channelId() {
        return notification.channelId();
    }

    public String templateId() {
        return notification.templateId();
    }

    public List<UUID> approverIds() {
        return approval.approverIds();
    }

    public Integer approvalTimeoutSeconds() {
        return approval.approvalTimeoutSeconds();
    }

    public String approvalTimeoutAction() {
        return approval.approvalTimeoutAction();
    }

    public List<UUID> agents() {
        return agentId() != null ? List.of(agentId()) : agentIds();
    }

    public List<String> upstreams() {
        return !upstreamStageKeys().isEmpty()
                ? upstreamStageKeys()
                : upstreamStageKey() == null ? List.of() : List.of(upstreamStageKey());
    }

    public static PipelineStageConfig empty() {
        return new PipelineStageConfig(
                null, null, null, List.of(), Map.of(), Map.of(), Map.of(), null, List.of(), List.of(), null, null, null,
                null, List.of(), null, null);
    }

    public static PipelineStageConfig build(UUID buildConfigId) {
        return new PipelineStageConfig(
                Objects.requireNonNull(buildConfigId, "buildConfigId"),
                null,
                null,
                List.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                null,
                List.of(),
                List.of(),
                null,
                null,
                null,
                null,
                List.of(),
                null,
                null);
    }

    public static PipelineStageConfig script(
            UUID scriptId,
            UUID agentId,
            Map<String, String> variables,
            Map<String, String> secretRefs,
            Map<String, String> environment) {
        return new PipelineStageConfig(
                null,
                Objects.requireNonNull(scriptId, "scriptId"),
                Objects.requireNonNull(agentId, "agentId"),
                List.of(),
                variables,
                secretRefs,
                environment,
                null,
                List.of(),
                List.of(),
                null,
                null,
                null,
                null,
                List.of(),
                null,
                null);
    }

    public static PipelineStageConfig scriptFanout(
            UUID scriptId,
            List<UUID> agentIds,
            Map<String, String> variables,
            Map<String, String> secretRefs,
            Map<String, String> environment) {
        return new PipelineStageConfig(
                null,
                Objects.requireNonNull(scriptId, "scriptId"),
                null,
                agentIds,
                variables,
                secretRefs,
                environment,
                null,
                List.of(),
                List.of(),
                null,
                null,
                null,
                null,
                List.of(),
                null,
                null);
    }

    public static PipelineStageConfig release(
            String upstreamStageKey, List<PipelineReleaseTargetConfig> targets, UUID preScriptId, UUID postScriptId) {
        return new PipelineStageConfig(
                null,
                null,
                null,
                List.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Objects.requireNonNull(upstreamStageKey, "upstreamStageKey"),
                List.of(),
                targets,
                preScriptId,
                postScriptId,
                null,
                null,
                List.of(),
                null,
                null);
    }

    public static PipelineStageConfig releaseV2(
            List<String> upstreamStageKeys,
            List<PipelineReleaseTargetConfig> targets,
            UUID preScriptId,
            UUID postScriptId) {
        return new PipelineStageConfig(
                null,
                null,
                null,
                List.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                upstreamStageKeys.size() == 1 ? upstreamStageKeys.getFirst() : null,
                upstreamStageKeys,
                targets,
                preScriptId,
                postScriptId,
                null,
                null,
                List.of(),
                null,
                null);
    }

    public static PipelineStageConfig notify(UUID channelId, String templateId, Map<String, String> variables) {
        return new PipelineStageConfig(
                null,
                null,
                null,
                List.of(),
                variables,
                Map.of(),
                Map.of(),
                null,
                List.of(),
                List.of(),
                null,
                null,
                Objects.requireNonNull(channelId, "channelId"),
                Objects.requireNonNull(templateId, "templateId"),
                List.of(),
                null,
                null);
    }

    public static PipelineStageConfig approval(List<UUID> approverIds, int timeoutSeconds, String timeoutAction) {
        return new PipelineStageConfig(
                null,
                null,
                null,
                List.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                null,
                List.of(),
                List.of(),
                null,
                null,
                null,
                null,
                approverIds,
                timeoutSeconds,
                timeoutAction);
    }
}
