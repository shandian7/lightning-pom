package com.lightningpom.core.pipeline;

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

    /** Same fields as {@link PipelineStageConfig}, with placeholder strings where ids used to be. */
    public record PortableStageConfig(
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

        public PortableStageConfig {
            agentIds = agentIds == null ? List.of() : List.copyOf(agentIds);
            variables = variables == null ? Map.of() : Map.copyOf(variables);
            secretRefs = secretRefs == null ? Map.of() : Map.copyOf(secretRefs);
            environment = environment == null ? Map.of() : Map.copyOf(environment);
            upstreamStageKeys = upstreamStageKeys == null ? List.of() : List.copyOf(upstreamStageKeys);
            targets = targets == null ? List.of() : List.copyOf(targets);
            approverIds = approverIds == null ? List.of() : List.copyOf(approverIds);
        }
    }

    public record PortableReleaseTarget(String agentId, String rootId, String path, String upstreamStageKey) {}
}
