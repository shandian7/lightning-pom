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
import com.lightningpom.core.pipeline.PipelineConcurrency;
import com.lightningpom.core.pipeline.PipelineDependency;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineParameter;
import com.lightningpom.core.pipeline.PipelineStageKind;
import java.util.List;
import java.util.Map;

/**
 * The only shape in which a template crosses a tenant boundary: no owner tenant id, no concrete
 * {@code build_config}/{@code script}/{@code agent}/{@code channel} ids, no secret references and no run
 * history. Every resource position is a placeholder the recipient has to bind in its own tenant.
 */
public record PipelineTemplatePortable(
        String name,
        String description,
        int formatVersion,
        int maxParallelStages,
        int maxParallelInstances,
        PipelineFailurePolicy defaultFailurePolicy,
        int runTimeoutSeconds,
        List<PipelineParameter> parameters,
        PipelineConcurrency concurrency,
        List<PortableStage> stages) {

    public PipelineTemplatePortable {
        parameters = parameters == null ? List.of() : List.copyOf(parameters);
        stages = stages == null ? List.of() : List.copyOf(stages);
    }

    public record PortableStage(
            String stageKey,
            PipelineStageKind kind,
            int positionIndex,
            int configVersion,
            PortableStageConfig config,
            PipelineFailurePolicy failurePolicy,
            PipelineRunIf runIf,
            int timeoutSeconds,
            boolean enabled,
            String parallelGroup,
            List<PipelineDependency> dependsOn,
            PipelineStageOrchestration orchestration) {

        public PortableStage {
            dependsOn = dependsOn == null ? List.of() : List.copyOf(dependsOn);
            orchestration = orchestration == null ? PipelineStageOrchestration.empty() : orchestration;
        }
    }

    /**
     * Same fields as {@link PipelineStageConfig}, with placeholder strings where ids used to be. The 17 flat
     * components are grouped into targets, environment, upstream, notify and approval; old accessors delegate.
     */
    @SuppressWarnings("PMD.ExcessiveParameterList")
    public record PortableStageConfig(
            @JsonUnwrapped PortableStageTargets targetGroup,
            @JsonUnwrapped PortableStageEnvironment envGroup,
            @JsonUnwrapped PortableStageUpstream upstream,
            @JsonUnwrapped PortableStageNotify notification,
            @JsonUnwrapped PortableStageApproval approval) {

        public PortableStageConfig {
            targetGroup = new PortableStageTargets(
                    targetGroup.buildConfigId(),
                    targetGroup.scriptId(),
                    targetGroup.agentId(),
                    targetGroup.agentIds() == null ? List.of() : List.copyOf(targetGroup.agentIds()));
            envGroup = new PortableStageEnvironment(
                    envGroup.variables() == null ? Map.of() : Map.copyOf(envGroup.variables()),
                    envGroup.secretRefs() == null ? Map.of() : Map.copyOf(envGroup.secretRefs()),
                    envGroup.environment() == null ? Map.of() : Map.copyOf(envGroup.environment()));
            upstream = new PortableStageUpstream(
                    upstream.upstreamStageKey(),
                    upstream.upstreamStageKeys() == null ? List.of() : List.copyOf(upstream.upstreamStageKeys()),
                    upstream.targets() == null ? List.of() : List.copyOf(upstream.targets()),
                    upstream.preScriptId(),
                    upstream.postScriptId());
            approval = new PortableStageApproval(
                    approval.approverIds() == null ? List.of() : List.copyOf(approval.approverIds()),
                    approval.approvalTimeoutSeconds(),
                    approval.approvalTimeoutAction());
        }

        public PortableStageConfig(
                String buildConfigId,
                String scriptId,
                String agentId,
                List<String> agentIds,
                Map<String, String> variables,
                Map<String, String> secretRefs,
                Map<String, String> environment,
                String upstreamStageKey,
                List<String> upstreamStageKeys,
                List<PortableReleaseTarget> targets,
                String preScriptId,
                String postScriptId,
                String channelId,
                String templateId,
                List<String> approverIds,
                Integer approvalTimeoutSeconds,
                String approvalTimeoutAction) {
            this(
                    new PortableStageTargets(buildConfigId, scriptId, agentId, agentIds),
                    new PortableStageEnvironment(variables, secretRefs, environment),
                    new PortableStageUpstream(upstreamStageKey, upstreamStageKeys, targets, preScriptId, postScriptId),
                    new PortableStageNotify(channelId, templateId),
                    new PortableStageApproval(approverIds, approvalTimeoutSeconds, approvalTimeoutAction));
        }

        public String buildConfigId() {
            return targetGroup.buildConfigId();
        }

        public String scriptId() {
            return targetGroup.scriptId();
        }

        public String agentId() {
            return targetGroup.agentId();
        }

        public List<String> agentIds() {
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

        public List<PortableReleaseTarget> targets() {
            return upstream.targets();
        }

        public String preScriptId() {
            return upstream.preScriptId();
        }

        public String postScriptId() {
            return upstream.postScriptId();
        }

        public String channelId() {
            return notification.channelId();
        }

        public String templateId() {
            return notification.templateId();
        }

        public List<String> approverIds() {
            return approval.approverIds();
        }

        public Integer approvalTimeoutSeconds() {
            return approval.approvalTimeoutSeconds();
        }

        public String approvalTimeoutAction() {
            return approval.approvalTimeoutAction();
        }
    }

    public record PortableReleaseTarget(String agentId, String rootId, String path, String upstreamStageKey) {}
}
