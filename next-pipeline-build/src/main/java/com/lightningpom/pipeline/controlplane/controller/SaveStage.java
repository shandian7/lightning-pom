package com.lightningpom.pipeline.controlplane.controller;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.lightningpom.core.pipeline.PipelineApprovalPolicy;
import com.lightningpom.core.pipeline.PipelineDependency;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineJoin;
import com.lightningpom.core.pipeline.PipelineRetry;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineSubPipeline;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineApiViewGroups.SaveStageConfig;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineApiViewGroups.SaveStageGraph;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineApiViewGroups.SaveStageIdentity;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineApiViewGroups.SaveStageOutput;
import com.lightningpom.pipeline.core.pipeline.PipelineMatrix;
import com.lightningpom.pipeline.core.pipeline.PipelineOutput;
import com.lightningpom.pipeline.core.pipeline.PipelineRepeat;
import com.lightningpom.pipeline.core.pipeline.PipelineRunIf;
import com.lightningpom.pipeline.core.pipeline.PipelineStageConfig;
import java.util.List;

@SuppressWarnings("PMD.ExcessiveParameterList")
record SaveStage(
        @JsonUnwrapped SaveStageIdentity identity,
        @JsonUnwrapped SaveStageConfig settings,
        @JsonUnwrapped SaveStageGraph graph,
        @JsonUnwrapped SaveStageOutput outputSettings) {
    public SaveStage(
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
                new SaveStageIdentity(stageKey, kind, positionIndex, configVersion),
                new SaveStageConfig(config, failurePolicy, runIf, timeoutSeconds, enabled, parallelGroup),
                new SaveStageGraph(dependsOn, when, join, retry, matrix, repeat, pipeline),
                new SaveStageOutput(outputs, concurrencyKey, approval));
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
