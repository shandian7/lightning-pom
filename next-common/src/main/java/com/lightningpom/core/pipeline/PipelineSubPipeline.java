package com.lightningpom.core.pipeline;

import java.util.Map;

/** Explicit synchronous or asynchronous child-pipeline invocation. */
public record PipelineSubPipeline(
        String definitionId,
        Long version,
        Mode mode,
        Map<String, String> parameters,
        Map<String, String> outputMapping,
        Map<String, String> artifactMapping,
        Boolean cancelChildren) {

    public enum Mode {
        SYNC,
        ASYNC
    }

    public PipelineSubPipeline {
        mode = mode == null ? Mode.SYNC : mode;
        parameters = parameters == null ? Map.of() : Map.copyOf(parameters);
        outputMapping = outputMapping == null ? Map.of() : Map.copyOf(outputMapping);
        artifactMapping = artifactMapping == null ? Map.of() : Map.copyOf(artifactMapping);
        cancelChildren = cancelChildren == null ? mode == Mode.SYNC : cancelChildren;
    }
}
