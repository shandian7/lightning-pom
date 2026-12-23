package com.lightningpom.pipeline.controlplane.api.groups;

import com.lightningpom.core.pipeline.PipelineApprovalPolicy;
import com.lightningpom.core.pipeline.PipelineConcurrency;
import com.lightningpom.core.pipeline.PipelineDependency;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineJoin;
import com.lightningpom.core.pipeline.PipelineRetry;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineSubPipeline;
import com.lightningpom.pipeline.controlplane.controller.PipelineParameterPayload;
import com.lightningpom.pipeline.core.pipeline.PipelineMatrix;
import com.lightningpom.pipeline.core.pipeline.PipelineOutput;
import com.lightningpom.pipeline.core.pipeline.PipelineRepeat;
import com.lightningpom.pipeline.core.pipeline.PipelineRunIf;
import com.lightningpom.pipeline.core.pipeline.PipelineStageConfig;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class PipelineApiViewGroups {

    private PipelineApiViewGroups() {}

    public record PipelineDefViewIdentity(
            UUID id, String name, String description, boolean enabled, int definitionVersion) {}

    public record PipelineDefViewLimits(
            int formatVersion,
            int maxParallelStages,
            int maxParallelInstances,
            boolean graphEditorEnabled,
            PipelineFailurePolicy defaultFailurePolicy,
            int runTimeoutSeconds) {}

    public record PipelineDefViewContent(
            List<PipelineParameterPayload> parameters,
            PipelineConcurrency concurrency,
            long nextRunNo,
            long createdAtEpochMillis,
            long updatedAtEpochMillis) {}

    public record StageDefViewIdentity(String stageKey, PipelineStageKind kind, int positionIndex, int configVersion) {}

    public record StageDefViewConfig(
            PipelineStageConfig config,
            String configJson,
            PipelineFailurePolicy failurePolicy,
            PipelineRunIf runIf,
            int timeoutSeconds,
            boolean enabled,
            String parallelGroup) {}

    public record StageDefViewGraph(
            List<PipelineDependency> dependsOn,
            String when,
            PipelineJoin join,
            PipelineRetry retry,
            PipelineMatrix matrix,
            PipelineRepeat repeat,
            PipelineSubPipeline pipeline) {}

    public record StageDefViewOutput(
            List<PipelineOutput> outputs, String concurrencyKey, PipelineApprovalPolicy approval) {}

    public record SimViewIds(UUID simulationId, UUID definitionId) {}

    public record SimViewPlan(
            List<String> topologicalOrder,
            List<List<String>> readyWaves,
            List<String> criticalPath,
            Map<String, String> conditionResults,
            Map<String, String> joinResults,
            int expectedConcurrencyPeak,
            int matrixInstances,
            int loopInstances) {}

    public record SimViewReport(List<String> warnings, List<String> errors) {}

    public record SimViewRetention(boolean dryRun, long createdAtEpochMillis, long expiresAtEpochMillis) {}

    public record SaveStageIdentity(
            String stageKey, PipelineStageKind kind, Integer positionIndex, Integer configVersion) {}

    public record SaveStageConfig(
            PipelineStageConfig config,
            PipelineFailurePolicy failurePolicy,
            PipelineRunIf runIf,
            Integer timeoutSeconds,
            Boolean enabled,
            String parallelGroup) {}

    public record SaveStageGraph(
            List<PipelineDependency> dependsOn,
            String when,
            PipelineJoin join,
            PipelineRetry retry,
            PipelineMatrix matrix,
            PipelineRepeat repeat,
            PipelineSubPipeline pipeline) {}

    public record SaveStageOutput(
            List<PipelineOutput> outputs, String concurrencyKey, PipelineApprovalPolicy approval) {}
}
