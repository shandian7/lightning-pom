package com.lightningpom.pipeline.controlplane.controller;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.lightningpom.core.pipeline.PipelineApprovalPolicy;
import com.lightningpom.core.pipeline.PipelineDependency;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineJoin;
import com.lightningpom.core.pipeline.PipelineRetry;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineSubPipeline;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineTemplateApiViewGroups.SaveTmplStageConfig;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineTemplateApiViewGroups.SaveTmplStageGraph;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineTemplateApiViewGroups.SaveTmplStageIdentity;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineTemplateApiViewGroups.SaveTmplStageOutput;
import com.lightningpom.pipeline.core.pipeline.PipelineMatrix;
import com.lightningpom.pipeline.core.pipeline.PipelineOutput;
import com.lightningpom.pipeline.core.pipeline.PipelineRepeat;
import com.lightningpom.pipeline.core.pipeline.PipelineRunIf;
import com.lightningpom.pipeline.core.pipeline.PipelineStageConfig;
import java.util.List;

@SuppressWarnings("PMD.ExcessiveParameterList")
record SavePipelineTemplateStage(
        @JsonUnwrapped SaveTmplStageIdentity identity,
        @JsonUnwrapped SaveTmplStageConfig settings,
        @JsonUnwrapped SaveTmplStageGraph graph,
        @JsonUnwrapped SaveTmplStageOutput outputSettings) {
    public SavePipelineTemplateStage(
            String stageKey,
            PipelineStageKind kind,
            Integer positionIndex,
            Integer configVersion,
            PipelineStageConfig config,
            PipelineFailurePolicy failurePolicy,
            PipelineRunIf runIf,
            Integer timeoutSeconds,
            Boolean enabled,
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
                new SaveTmplStageIdentity(stageKey, kind, positionIndex, configVersion),
                new SaveTmplStageConfig(config, failurePolicy, runIf, timeoutSeconds, enabled, parallelGroup),
                new SaveTmplStageGraph(dependsOn, when, join, retry, matrix, repeat, pipeline),
                new SaveTmplStageOutput(outputs, concurrencyKey, approval));
    }

    public String stageKey() {
        return identity.stageKey();
    }

    public PipelineStageKind kind() {
        return identity.kind();
    }

    public Integer positionIndex() {
        return identity.positionIndex();
    }

    public Integer configVersion() {
        return identity.configVersion();
    }

    public PipelineStageConfig config() {
        return settings.config();
    }

    public PipelineFailurePolicy failurePolicy() {
        return settings.failurePolicy();
    }

    public PipelineRunIf runIf() {
        return settings.runIf();
    }

    public Integer timeoutSeconds() {
        return settings.timeoutSeconds();
    }

    public Boolean enabled() {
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
}
