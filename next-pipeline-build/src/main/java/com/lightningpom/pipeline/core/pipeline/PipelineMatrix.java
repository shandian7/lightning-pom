package com.lightningpom.pipeline.core.pipeline;

import java.util.List;
import java.util.Map;

/** Bounded Cartesian fan-out for a v2 stage. */
public record PipelineMatrix(
        Map<String, Object> axes,
        List<Map<String, Object>> include,
        List<Map<String, Object>> exclude,
        int maxInstances,
        FailureMode failureMode,
        Integer quorum,
        Integer maxFailures,
        Collect collect) {

    public enum FailureMode {
        ALL,
        QUORUM,
        ANY
    }

    public enum Collect {
        LIST,
        MAP,
        FIRST
    }

    public PipelineMatrix {
        axes = PipelineValues.immutableMap(axes);
        include = PipelineValues.immutableMaps(include);
        exclude = PipelineValues.immutableMaps(exclude);
        maxInstances = maxInstances <= 0 ? 100 : maxInstances;
        failureMode = failureMode == null ? FailureMode.ALL : failureMode;
        collect = collect == null ? Collect.LIST : collect;
    }
}
