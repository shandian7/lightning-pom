package com.lightningpom.pipeline.controlplane.controller;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.lightningpom.core.pipeline.PipelineConcurrency;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineApiViewGroups.PipelineDefViewContent;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineApiViewGroups.PipelineDefViewIdentity;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineApiViewGroups.PipelineDefViewLimits;
import java.util.List;
import java.util.UUID;

@SuppressWarnings("PMD.ExcessiveParameterList")
record PipelineDefinitionView(
        @JsonUnwrapped PipelineDefViewIdentity identity,
        @JsonUnwrapped PipelineDefViewLimits limits,
        @JsonUnwrapped PipelineDefViewContent content,
        List<PipelineStageDefinitionView> stages) {
    public PipelineDefinitionView(
            UUID id,
            String name,
            String description,
            boolean enabled,
            int definitionVersion,
            int formatVersion,
            int maxParallelStages,
            int maxParallelInstances,
            boolean graphEditorEnabled,
            PipelineFailurePolicy defaultFailurePolicy,
            int runTimeoutSeconds,
            List<PipelineParameterPayload> parameters,
            PipelineConcurrency concurrency,
            long nextRunNo,
            long createdAtEpochMillis,
            long updatedAtEpochMillis,
            List<PipelineStageDefinitionView> stages) {
        this(
                new PipelineDefViewIdentity(id, name, description, enabled, definitionVersion),
                new PipelineDefViewLimits(
                        formatVersion,
                        maxParallelStages,
                        maxParallelInstances,
                        graphEditorEnabled,
                        defaultFailurePolicy,
                        runTimeoutSeconds),
                new PipelineDefViewContent(
                        parameters, concurrency, nextRunNo, createdAtEpochMillis, updatedAtEpochMillis),
                stages);
    }

    public UUID id() {
        return identity.id();
    }

    public String name() {
        return identity.name();
    }

    public String description() {
        return identity.description();
    }

    public boolean enabled() {
        return identity.enabled();
    }

    public int definitionVersion() {
        return identity.definitionVersion();
    }

    public int formatVersion() {
        return limits.formatVersion();
    }

    public int maxParallelStages() {
        return limits.maxParallelStages();
    }

    public int maxParallelInstances() {
        return limits.maxParallelInstances();
    }

    public boolean graphEditorEnabled() {
        return limits.graphEditorEnabled();
    }

    public PipelineFailurePolicy defaultFailurePolicy() {
        return limits.defaultFailurePolicy();
    }

    public int runTimeoutSeconds() {
        return limits.runTimeoutSeconds();
    }

    public List<PipelineParameterPayload> parameters() {
        return content.parameters();
    }

    public PipelineConcurrency concurrency() {
        return content.concurrency();
    }

    public long nextRunNo() {
        return content.nextRunNo();
    }

    public long createdAtEpochMillis() {
        return content.createdAtEpochMillis();
    }

    public long updatedAtEpochMillis() {
        return content.updatedAtEpochMillis();
    }
}
