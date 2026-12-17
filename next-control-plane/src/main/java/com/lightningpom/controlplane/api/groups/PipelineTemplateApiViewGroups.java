package com.lightningpom.controlplane.api.groups;

import com.lightningpom.core.pipeline.PipelineApprovalPolicy;
import com.lightningpom.core.pipeline.PipelineDependency;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineJoin;
import com.lightningpom.core.pipeline.PipelineMatrix;
import com.lightningpom.core.pipeline.PipelineOutput;
import com.lightningpom.core.pipeline.PipelineRepeat;
import com.lightningpom.core.pipeline.PipelineRetry;
import com.lightningpom.core.pipeline.PipelineRunIf;
import com.lightningpom.core.pipeline.PipelineStageConfig;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineSubPipeline;
import java.util.List;

public final class PipelineTemplateApiViewGroups {

    private PipelineTemplateApiViewGroups() {}

    public record TmplStageViewIdentity(
            String stageKey, PipelineStageKind kind, int positionIndex, int configVersion) {}

    public record TmplStageViewConfig(
            PipelineStageConfig config,
            String configJson,
            PipelineFailurePolicy failurePolicy,
            PipelineRunIf runIf,
            int timeoutSeconds,
            boolean enabled,
            String parallelGroup) {}

    public record TmplStageViewGraph(
            List<PipelineDependency> dependsOn,
            String when,
            PipelineJoin join,
            PipelineRetry retry,
            PipelineMatrix matrix,
            PipelineRepeat repeat,
            PipelineSubPipeline pipeline) {}

    public record TmplStageViewOutput(
            List<PipelineOutput> outputs, String concurrencyKey, PipelineApprovalPolicy approval) {}

    public record SaveTmplStageIdentity(
            String stageKey, PipelineStageKind kind, Integer positionIndex, Integer configVersion) {}

    public record SaveTmplStageConfig(
            PipelineStageConfig config,
            PipelineFailurePolicy failurePolicy,
            PipelineRunIf runIf,
            Integer timeoutSeconds,
            Boolean enabled,
            String parallelGroup) {}

    public record SaveTmplStageGraph(
            List<PipelineDependency> dependsOn,
            String when,
            PipelineJoin join,
            PipelineRetry retry,
            PipelineMatrix matrix,
            PipelineRepeat repeat,
            PipelineSubPipeline pipeline) {}

    public record SaveTmplStageOutput(
            List<PipelineOutput> outputs, String concurrencyKey, PipelineApprovalPolicy approval) {}
}
