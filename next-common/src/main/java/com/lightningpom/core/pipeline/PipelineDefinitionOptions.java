package com.lightningpom.core.pipeline;

import java.util.List;

/** Format and orchestration policy shared by definitions and tenant-local templates. */
public record PipelineDefinitionOptions(
        int formatVersion,
        int maxParallelStages,
        int maxParallelInstances,
        PipelineFailurePolicy defaultFailurePolicy,
        int runTimeoutSeconds,
        List<PipelineParameter> parameters,
        PipelineConcurrency concurrency) {

    public PipelineDefinitionOptions {
        defaultFailurePolicy = defaultFailurePolicy == null
                ? (formatVersion == 2 ? PipelineFailurePolicy.STOP_PIPELINE : PipelineFailurePolicy.STOP)
                : defaultFailurePolicy;
        parameters = parameters == null ? List.of() : List.copyOf(parameters);
        if (concurrency != null) {
            concurrency = concurrency.withStageLimit(maxParallelStages);
        }
    }

    public static PipelineDefinitionOptions v1Defaults() {
        return new PipelineDefinitionOptions(1, 8, 100, PipelineFailurePolicy.STOP, 86400, List.of(), null);
    }

    public static PipelineDefinitionOptions v2Defaults() {
        return new PipelineDefinitionOptions(2, 8, 100, PipelineFailurePolicy.STOP_PIPELINE, 86400, List.of(), null);
    }
}
