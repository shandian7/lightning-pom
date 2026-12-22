package com.lightningpom.pipeline.core.pipeline;

import java.util.List;

/** Frozen instance expansion stored on the top-level stage aggregate. */
public record PipelineInstancePlan(
        List<PipelineInstanceSpec> bases, List<PipelineInstanceSpec> instances, boolean complete) {
    public PipelineInstancePlan(List<PipelineInstanceSpec> bases, List<PipelineInstanceSpec> instances) {
        this(bases, instances, false);
    }

    public PipelineInstancePlan {
        bases = bases == null ? List.of() : List.copyOf(bases);
        instances = instances == null ? List.of() : List.copyOf(instances);
    }
}
