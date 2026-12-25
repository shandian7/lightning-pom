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
package com.lightningpom.pipeline.controlplane.controller;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.lightningpom.core.pipeline.PipelineApprovalPolicy;
import com.lightningpom.core.pipeline.PipelineDependency;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineJoin;
import com.lightningpom.core.pipeline.PipelineRetry;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineSubPipeline;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineTemplateApiViewGroups.TmplStageViewConfig;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineTemplateApiViewGroups.TmplStageViewGraph;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineTemplateApiViewGroups.TmplStageViewIdentity;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineTemplateApiViewGroups.TmplStageViewOutput;
import com.lightningpom.pipeline.core.pipeline.PipelineMatrix;
import com.lightningpom.pipeline.core.pipeline.PipelineOutput;
import com.lightningpom.pipeline.core.pipeline.PipelineRepeat;
import com.lightningpom.pipeline.core.pipeline.PipelineRunIf;
import com.lightningpom.pipeline.core.pipeline.PipelineStageConfig;
import com.lightningpom.pipeline.core.pipeline.PipelineStageViewSource;
import java.util.List;

@SuppressWarnings("PMD.ExcessiveParameterList")
record PipelineTemplateStageView(
        @JsonUnwrapped TmplStageViewIdentity identity,
        @JsonUnwrapped TmplStageViewConfig settings,
        @JsonUnwrapped TmplStageViewGraph graph,
        @JsonUnwrapped TmplStageViewOutput outputSettings) {
    public PipelineTemplateStageView(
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
            List<PipelineDependency> dependsOn,
            String when,
            PipelineJoin join,
            PipelineRetry retry,
            PipelineMatrix matrix,
            PipelineRepeat repeat,
            PipelineSubPipeline pipeline,
            List<PipelineOutput> outputs,
            String concurrencyKey,
            PipelineApprovalPolicy approval) {
        this(
                new TmplStageViewIdentity(stageKey, kind, positionIndex, configVersion),
                new TmplStageViewConfig(
                        config, configJson, failurePolicy, runIf, timeoutSeconds, enabled, parallelGroup),
                new TmplStageViewGraph(dependsOn, when, join, retry, matrix, repeat, pipeline),
                new TmplStageViewOutput(outputs, concurrencyKey, approval));
    }

    public String stageKey() {
        return identity.stageKey();
    }

    public PipelineStageKind kind() {
        return identity.kind();
    }

    public int positionIndex() {
        return identity.positionIndex();
    }

    public int configVersion() {
        return identity.configVersion();
    }

    public PipelineStageConfig config() {
        return settings.config();
    }

    public String configJson() {
        return settings.configJson();
    }

    public PipelineFailurePolicy failurePolicy() {
        return settings.failurePolicy();
    }

    public PipelineRunIf runIf() {
        return settings.runIf();
    }

    public int timeoutSeconds() {
        return settings.timeoutSeconds();
    }

    public boolean enabled() {
        return settings.enabled();
    }

    public String parallelGroup() {
        return settings.parallelGroup();
    }

    public List<PipelineDependency> dependsOn() {
        return graph.dependsOn();
    }

    public String when() {
        return graph.when();
    }

    public PipelineJoin join() {
        return graph.join();
    }

    public PipelineRetry retry() {
        return graph.retry();
    }

    public PipelineMatrix matrix() {
        return graph.matrix();
    }

    public PipelineRepeat repeat() {
        return graph.repeat();
    }

    public PipelineSubPipeline pipeline() {
        return graph.pipeline();
    }

    public List<PipelineOutput> outputs() {
        return outputSettings.outputs();
    }

    public String concurrencyKey() {
        return outputSettings.concurrencyKey();
    }

    public PipelineApprovalPolicy approval() {
        return outputSettings.approval();
    }

    // CPD-OFF: the template and definition API views intentionally expose the same stage fields.
    public static PipelineTemplateStageView from(PipelineStageViewSource stage) {
        return new PipelineTemplateStageView(
                stage.stageKey(),
                stage.kind(),
                stage.positionIndex(),
                stage.configVersion(),
                stage.config(),
                stage.configJson(),
                stage.failurePolicy(),
                stage.runIf(),
                stage.timeoutSeconds(),
                stage.enabled(),
                stage.parallelGroup(),
                stage.dependsOn(),
                stage.orchestration().when(),
                stage.orchestration().join(),
                stage.orchestration().retry(),
                stage.orchestration().matrix(),
                stage.orchestration().repeat(),
                stage.orchestration().pipeline(),
                stage.orchestration().outputs(),
                stage.orchestration().concurrencyKey(),
                stage.orchestration().approval());
    }
    // CPD-ON
}
