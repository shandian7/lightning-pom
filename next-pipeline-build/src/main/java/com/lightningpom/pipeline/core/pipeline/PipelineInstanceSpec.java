package com.lightningpom.pipeline.core.pipeline;

import java.util.Map;
import java.util.Objects;

/** One frozen matrix/repeat/target instance of a v2 stage. */
public record PipelineInstanceSpec(
        String instanceKey,
        String baseKey,
        String stageKey,
        int instanceIndex,
        Map<String, Object> matrixValues,
        int repeatIndex,
        Object repeatItem,
        String targetKey) {
    public PipelineInstanceSpec {
        Objects.requireNonNull(instanceKey, "instanceKey");
        Objects.requireNonNull(baseKey, "baseKey");
        matrixValues = PipelineValues.immutableMap(matrixValues);
        targetKey = targetKey == null ? "" : targetKey;
    }
}
