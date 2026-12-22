package com.lightningpom.pipeline.core.pipeline;

import java.util.Map;

/** Explicit inputs to a side-effect-free graph simulation. */
public record PipelineSimulationRequest(
        Map<String, Object> parameters,
        Map<String, String> statuses,
        Map<String, Map<String, Object>> outputs,
        boolean dryRun) {

    public PipelineSimulationRequest {
        parameters = parameters == null ? Map.of() : Map.copyOf(parameters);
        statuses = statuses == null ? Map.of() : Map.copyOf(statuses);
        outputs = outputs == null ? Map.of() : Map.copyOf(outputs);
    }

    public PipelineSimulationRequest(Map<String, Object> parameters, Map<String, String> statuses) {
        this(parameters, statuses, Map.of(), false);
    }
}
